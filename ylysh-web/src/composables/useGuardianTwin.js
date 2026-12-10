import { computed, markRaw, onBeforeUnmount, reactive, ref } from 'vue'
import {
  ACESFilmicToneMapping,
  Clock,
  DirectionalLight,
  PerspectiveCamera,
  Scene,
  SRGBColorSpace,
  Vector3,
  WebGLRenderer
} from 'three'
import { OrbitCamera } from '../three/guardianTwin/orbitControls'
import { EnvironmentController } from '../three/guardianTwin/environmentController'
import { AnimationController } from '../three/guardianTwin/animationController'
import { ResourceManager, disposeObject } from '../three/guardianTwin/resourceManager'
import { loadGuardianModel } from '../three/guardianTwin/modelLoader'
import {
  DEFAULT_SCENE_CONFIG,
  DEFAULT_SCENE_CONFIG_URL,
  loadSceneConfig
} from '../three/guardianTwin/sceneConfig'
import { twinError, twinLog, twinStage } from '../three/guardianTwin/twinLogger'
import { lipLevel } from './useLipSync'

/** 模型地址：当前用 elder-female.glb 代跑阶段二，正式伙伴模型待建模后替换 */
const DEFAULT_MODEL = '/digital-human/elder-female.glb'
/** 加载失败自动重试次数（不含首次），移动端弱网也能自愈 */
const MAX_ATTEMPTS = 3
/** 每次重试前的退避基数（毫秒），按次数线性增长 */
const RETRY_BASE_DELAY = 600

/** @returns {{state: Readonly<import('vue').UnwrapNestedRefs<object>>, init: Function, setState: Function, setScene: Function, setExpression: Function, toggleRotate: Function, resetView: Function, destroy: Function}} */
export function useGuardianTwin() {
  const state = reactive({
    ready: false,
    loading: false,
    /** 0~100，供加载提示展示 */
    progress: 0,
    /** 当前第几次尝试（1 起） */
    attempt: 0,
    degraded: false,
    error: '',
    scene: 'home',
    autoRotate: false,
    /** 场景配置来源：default（内置默认）/ file（scene-config.json），供验收排查 */
    sceneConfigSource: 'default',
    character: { state: 'idle' },
    expression: 'neutral',
    /** 资源观测：已登记的可释放对象数，排查内存泄漏用 */
    tracked: 0
  })

  const host = ref(null)
  const modelUrl = ref(DEFAULT_MODEL)
  const sceneRef = ref(null)
  const asset = ref(null)
  const mgr = new ResourceManager()

  let renderer = null
  let env = null
  let anim = null
  let orbit = null
  /** 场景配置（归一化后）；null 表示使用内置默认 */
  let sceneConfig = null
  let raf = 0
  let ro = null
  let io = null
  let onContextLost = null
  let running = false
  let inited = false
  // 口型埋点节流：speaking 期间 lipLevel 持续变化，只记录峰值样本，避免刷屏
  let lastLipLogAt = 0
  const clock = new Clock()
  // 减少动效偏好：只影响动画层，不影响模型加载
  const reducedMotion = { value: detectReducedMotion() }

  const expression = computed({
    get: () => state.expression,
    set: (value) => {
      state.expression = value
      anim?.setExpression(value)
    }
  })

  const unsupported = computed(() => state.degraded)

  /**
   * 初始化 3D 场景。加载失败按 MAX_ATTEMPTS 自动重试，全部失败才降级。
   * @param {HTMLElement} hostEl 容器（div），渲染 canvas 会挂进去
   */
  async function init(hostEl, options = {}) {
    if (!hostEl) return null
    reset()
    host.value = hostEl
    inited = true
    state.loading = true
    state.degraded = false
    state.error = ''
    state.progress = 0
    modelUrl.value = options.modelUrl || DEFAULT_MODEL

    const maxAttempts = Number(options.maxAttempts) > 0 ? Number(options.maxAttempts) : MAX_ATTEMPTS
    let lastError = null

    for (let attempt = 1; attempt <= maxAttempts; attempt++) {
      state.attempt = attempt
      twinStage('download', attempt > 1 ? 'retry' : 'start', {
        url: modelUrl.value,
        attempt,
        maxAttempts
      })
      try {
        const loaded = await boot(options)
        state.loading = false
        state.ready = true
        state.tracked = mgr.size
        twinStage('download', 'ok', { attempt, bytes: loaded.meta.bytes, ms: loaded.meta.elapsedMs })
        return loaded
      } catch (error) {
        lastError = error
        // 本次尝试的 renderer / 模型 / 观察器全部回收，避免重试叠加显存与 canvas
        cleanupRuntime()
        twinStage(stageOf(error), 'fail', {
          attempt,
          code: error?.code,
          message: error?.message
        })
        if (attempt < maxAttempts) {
          await delay(RETRY_BASE_DELAY * attempt)
        }
      }
    }

    state.loading = false
    state.progress = 0
    state.degraded = true
    state.error = lastError?.message || '3D 场景初始化失败'
    twinError('runtime', `加载失败已降级（重试 ${maxAttempts} 次）`, {
      code: lastError?.code,
      message: lastError?.message
    })
    return null
  }

  /** 单次启动：渲染上下文 + 模型 + 动画 + 环境 + 观察器 */
  async function boot(options = {}) {
    const scene = new Scene()
    // three 对象必须绕开 Vue 响应式：被 Proxy 包过后渲染会读写到只读属性而报错
    sceneRef.value = markRaw(scene)
    env = new EnvironmentController()
    // 环境控制器自带独立 Scene（灯光 / 地面 / 背景都在里面），
    // 必须挂到渲染场景下，否则模型与灯光只进了 env.scene，画布只剩一片背景色
    scene.add(env.scene)
    // 先用内置默认把场景立起来，避免等待配置期间出现空背景
    env.setMode(state.scene, null)
    scene.background = env.scene.background

    // 场景配置体积小、超时短，与模型下载并行；失败/校验不过一律降级到内置默认
    const configTask = loadSceneConfig(options.sceneConfigUrl || DEFAULT_SCENE_CONFIG_URL, {
      timeout: options.sceneConfigTimeout,
      signal: options.signal
    })
    // 模型加载先失败时会提前抛出，配置任务可能无人接管；挂一个空处理避免未捕获拒绝
    configTask.catch(() => {})

    const isCoarse = typeof matchMedia === 'function' && matchMedia('(pointer: coarse)').matches
    // 移动端 DPR 封顶，避免高分屏把帧缓冲撑到掉帧/触发上下文丢失
    const pixelRatio = Math.min(window.devicePixelRatio || 1, isCoarse ? 1.5 : 2)
    try {
      renderer = new WebGLRenderer({
        antialias: true,
        alpha: true,
        powerPreference: 'low-power'
      })
      renderer.setPixelRatio(pixelRatio)
      renderer.setSize(host.value.clientWidth, host.value.clientHeight)
      renderer.outputColorSpace = SRGBColorSpace
      renderer.toneMapping = ACESFilmicToneMapping
      renderer.toneMappingExposure = 1.05
      // 先清掉容器里可能残留的 canvas，防止重复 init 叠加
      host.value.querySelectorAll('canvas').forEach((item) => item.remove())
      host.value.appendChild(renderer.domElement)
    } catch (error) {
      throw Object.assign(new Error(`WebGL 初始化失败：${error?.message || error}`), {
        code: 'TWIN_WEBGL',
        cause: error
      })
    }

    // WebGL 上下文丢失（移动端切后台、显存回收）后不再恢复，直接降级并可重试
    onContextLost = (event) => {
      event.preventDefault()
      twinError('runtime', 'WebGL 上下文丢失，已停止渲染', { attempt: state.attempt })
      stop()
      state.degraded = true
      state.error = '显卡上下文丢失，请点击重新加载'
      state.ready = false
    }
    renderer.domElement.addEventListener('webglcontextlost', onContextLost)

    const key = new DirectionalLight(0xfff1dd, 2.4)
    key.position.set(2.2, 3.0, 2.4)
    scene.add(key)

    state.progress = 8
    const loaded = await loadGuardianModel(modelUrl.value, mgr, {
      onProgress: ({ ratio }) => {
        state.progress = Math.round(8 + Math.min(1, ratio) * 72)
      },
      timeout: options.timeout,
      signal: options.signal
    })
    state.progress = 84

    if (options.signal?.aborted) {
      // 复用 mgr.released，避免与 mgr.dispose() 重复释放同一批资源
      disposeObject(loaded.model, mgr.released)
      mgr.dispose()
      throw Object.assign(new Error('已取消'), { code: 'TWIN_ABORTED' })
    }

    // 配置下载与模型下载并行，此时应已就绪；异常一律按内置默认处理，不阻断渲染
    sceneConfig = await settleSceneConfig(configTask)
    state.sceneConfigSource = sceneConfig ? 'file' : 'default'
    env.setMode(state.scene, sceneConfig)

    asset.value = markRaw(loaded)
    env.scene.add(loaded.model)
    anim = new AnimationController(loaded.model, loaded.clips)
    anim.setReduced(reducedMotion.value)

    const cam = pickCamera(sceneConfig, state.scene)
    const frame = loaded.frame
    const camera = new PerspectiveCamera(42, host.value.clientWidth / host.value.clientHeight, 0.1, 50)
    // 取景以「全身入画」为准：脚底在 y=0，目标放在躯干中段，距离按身高推算，
    // 否则 3/4 侧机位会把脚裁掉（验收页需要看清完整比例）
    const distance = Math.max(frame.height * cam.distanceHeight, frame.radius * cam.distanceRadius)
    camera.position.set(frame.center.x + distance * 0.58, frame.center.y + frame.height * 0.3, frame.center.z + distance)
    orbit = new OrbitCamera(camera, renderer.domElement, {
      target: new Vector3(frame.center.x, frame.center.y + frame.height * cam.targetYOffset, frame.center.z),
      minDistance: Math.max(frame.height * cam.minDistance, 0.8),
      maxDistance: Math.max(frame.height * cam.maxDistance, 4.5),
      minPolar: cam.minPolar,
      maxPolar: Math.PI / 2 + cam.maxPolarExtra
    })

    // 老浏览器/测试环境可能没有观察器，缺一个都不该阻断渲染
    if (typeof ResizeObserver !== 'undefined') {
      ro = new ResizeObserver(resize)
      ro.observe(host.value)
    }
    if (typeof IntersectionObserver !== 'undefined') {
      io = new IntersectionObserver(() => resume(), { threshold: 0.02 })
      io.observe(renderer.domElement)
    }

    resize()
    state.progress = 100
    running = true
    clock.start()
    tick()
    return loaded
  }

  function tick() {
    raf = requestAnimationFrame(tick)
    // 页面不可见时跳过场景更新与渲染，降低后台 CPU/GPU 占用
    if (document.hidden) return
    if (!renderer) return
    const camera = currentCamera()
    if (!camera || !sceneRef.value) return
    const dt = Math.min(clock.getDelta(), 0.05)
    env?.update(dt)
    anim?.update(dt)
    orbit?.update(dt)
    if (anim?.currentState === 'speaking' && lipLevel.value > 0) {
      anim.setMouthOpen(lipLevel.value)
      if (Date.now() - lastLipLogAt > 1500) {
        lastLipLogAt = Date.now()
        twinLog('state', '口型跟随 lipLevel', { lipLevel: Number(lipLevel.value.toFixed(3)) })
      }
    }
    renderer.render(sceneRef.value, camera)
  }

  /** 渲染相机由 orbit 持有，这里只做取用，避免重复持有第二份引用 */
  function currentCamera() {
    return orbit?.camera
  }

  function resize() {
    if (!host.value || !renderer) return
    const width = host.value.clientWidth || 1
    const height = host.value.clientHeight || 1
    renderer.setSize(width, height)
    const camera = currentCamera()
    if (!camera) return
    camera.aspect = width / height
    camera.updateProjectionMatrix()
  }

  function resume() {
    if (!renderer) return
    const camera = currentCamera()
    if (camera) {
      camera.aspect = (host.value.clientWidth || 1) / (host.value.clientHeight || 1)
      camera.updateProjectionMatrix()
    }
    resize()
    if (running) return
    running = true
    clock.start()
    tick()
  }

  function stop() {
    running = false
    cancelAnimationFrame(raf)
  }

  /** 回收本次启动产生的运行时（渲染器 / 模型 / 观察器 / DOM canvas） */
  function cleanupRuntime() {
    stop()
    io?.disconnect()
    ro?.disconnect()
    io = null
    ro = null
    orbit?.dispose()
    orbit = null
    anim?.dispose()
    anim = null
    if (renderer) {
      renderer.domElement.removeEventListener('webglcontextlost', onContextLost)
      onContextLost = null
      renderer.domElement.remove()
      renderer.forceContextLoss()
      renderer.dispose()
      renderer = null
    }
    if (asset.value) {
      env?.scene.remove(asset.value.model)
      // 模型资源整树释放，保证重试后显存/内存回落；
      // 复用 mgr.released，避免与后续 mgr.dispose() 重复释放
      disposeObject(asset.value.model, mgr.released)
      asset.value = null
    }
    if (env) {
      env.dispose()
      env = null
    }
    sceneRef.value = null
    mgr.dispose()
  }

  function reset() {
    cleanupRuntime()
    Object.assign(state, {
      ready: false,
      loading: false,
      progress: 0,
      attempt: 0,
      degraded: false,
      error: '',
      scene: state.scene,
      autoRotate: false,
      sceneConfigSource: 'default',
      character: { state: 'idle' },
      expression: 'neutral',
      tracked: 0
    })
  }

  function destroy() {
    if (!inited) return
    inited = false
    cleanupRuntime()
    host.value = null
  }

  function setState(patch) {
    Object.assign(state.character, patch.character || {})
    if (patch.character?.state) {
      anim?.setState(patch.character.state)
      // 状态联动埋点：记录注入的状态、实际播放的 clip 与减少动效开关，供 S6 逐状态验收复核
      twinLog('state', `状态注入 ${patch.character.state}`, {
        state: patch.character.state,
        clip: anim?.currentState || null,
        reduced: !!anim?.reduced
      })
    }
  }

  function setScene(scene) {
    state.scene = scene
    env?.setMode(scene, sceneConfig)
    if (env) sceneRef.value.background = env.scene.background
  }

  function setExpression(value) {
    expression.value = value
  }

  function toggleRotate() {
    state.autoRotate = !state.autoRotate
    if (orbit) orbit.autoRotate = state.autoRotate
  }

  function resetView() {
    orbit?.reset()
  }

  /**
   * 以下四个为无骨架形态键的手指 / 关节控制入口，直接委托给 AnimationController，
   * 供展示页或业务侧按需调用；未加载完成时静默跳过，不抛错。
   */
  function setFinger(side, finger, curl = 0, extend = 0) {
    anim?.setFinger(side, finger, curl, extend)
  }

  function setJoint(side, joint, value) {
    anim?.setJoint(side, joint, value)
  }

  function setHandPose(pose) {
    anim?.setHandPose(pose)
  }

  function resetJoints() {
    anim?.resetJoints()
  }

  onBeforeUnmount(destroy)

  twinLog('runtime', '组合式函数已创建', { model: DEFAULT_MODEL })

  return {
    state,
    expression,
    unsupported,
    init,
    setState,
    setScene,
    setExpression,
    toggleRotate,
    resetView,
    setFinger,
    setJoint,
    setHandPose,
    resetJoints,
    destroy
  }
}

function delay(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

/**
 * 等待场景配置任务。外层取消（signal.aborted）时原样抛出，交由 boot 统一判定为 TWIN_ABORTED；
 * 其余失败已在 loadSceneConfig 内部降级为 null，这里只做兜底。
 */
async function settleSceneConfig(task) {
  try {
    return await task
  } catch (error) {
    if (error?.name === 'AbortError' || error?.code === 'TWIN_ABORTED') throw error
    twinError('scene-config', `配置结果异常，按内置默认处理：${error?.message || error}`, {})
    return null
  }
}

/** 取某模式的相机参数：内置默认 < 文件配置 */
function pickCamera(config, mode) {
  const base = DEFAULT_SCENE_CONFIG.scenes[mode]?.camera || DEFAULT_SCENE_CONFIG.scenes.showcase.camera
  const given = config?.scenes?.[mode]?.camera
  return given && typeof given === 'object' ? { ...base, ...given } : base
}

/** 埋点阶段归类：渲染上下文 / 下载 / 解析，便于按链路定位失败根因 */
function stageOf(error) {
  const code = error?.code || ''
  if (code === 'TWIN_WEBGL' || code === 'TWIN_RENDER_INIT') return 'render'
  if (code === 'TWIN_TIMEOUT' || code === 'TWIN_NETWORK' || code === 'TWIN_HTTP_STATUS') return 'download'
  return 'parse'
}

/** 系统「减少动态效果」偏好，缺 matchMedia 的环境按不减少处理 */
function detectReducedMotion() {
  return typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches
}
