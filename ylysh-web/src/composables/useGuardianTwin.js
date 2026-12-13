import { computed, markRaw, onBeforeUnmount, reactive, ref } from 'vue'
import {
  ACESFilmicToneMapping,
  Clock,
  DirectionalLight,
  PCFShadowMap,
  PerspectiveCamera,
  Scene,
  SRGBColorSpace,
  Vector3,
  WebGLRenderer
} from 'three'
import { OrbitCamera } from '../three/guardianTwin/orbitControls'
import { EnvironmentController } from '../three/guardianTwin/environmentController'
import { AnimationController } from '../three/guardianTwin/animationController'
import { RigController, normalizeClipTiming } from '../three/guardianTwin/rigController'
import { ResourceManager, disposeObject } from '../three/guardianTwin/resourceManager'
import { AppearanceController } from '../three/guardianTwin/appearanceController'
import { loadGuardianModel } from '../three/guardianTwin/modelLoader'
import {
  createLoaderExtension,
  evaluateRolloutAlert,
  LOADER_EVENTS,
  resolveRolloutFlag
} from '../three/guardianTwin/loader'
import {
  DEFAULT_SCENE_CONFIG,
  DEFAULT_SCENE_CONFIG_URL,
  loadSceneConfig
} from '../three/guardianTwin/sceneConfig'
import { EffectRuntime, collectEnv } from '../three/guardianTwin/effects'
import { twinError, twinLog, twinStage } from '../three/guardianTwin/twinLogger'
import { lipActive, lipLevel, lipViseme } from './useLipSync'

/** 模型地址：统一指向带骨架的正式伙伴模型 guardian-b（54 骨骼 / 10 动画 / 12 形态键） */
const DEFAULT_MODEL = '/digital-human/guardian-b/guardian-b.min.glb'
/**
 * guardian-b 的静置姿态是 T-pose，且多数 clip 只驱动躯干与头，
 * 装载时用常驻语义姿态还原「放松站姿」：上臂下垂 + 轻微屈肘 + 锁骨下沉，
 * 左右保留很小的不对称量，避免左右镜像导致的生硬感。
 */
const GUARDIAN_B_MODEL = 'guardian-b'
const GUARDIAN_B_BASE_POSE = {
  leftArmDown: 1,
  rightArmDown: 1,
  leftElbowRelax: 1,
  rightElbowRelax: 1,
  leftShoulderDrop: 1,
  rightShoulderDrop: 1
}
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
    /** 播放控制快照（控制条读取）：clip / 进度 / 速度 / 循环模式 / 暂停态 */
    playback: {
      clip: '',
      time: 0,
      duration: 0,
      progress: 0,
      speed: 1,
      loop: 'repeat',
      paused: false,
      playing: false,
      reduced: false,
      sequence: null
    },
    /** 外观定制（肤色 / 发色 / 服装配色 / 发型 / 身高体型），由 AppearanceController 落地 */
    appearance: {
      skin: '#ffffff',
      hair: '#ffffff',
      outfit: '#ffffff',
      hairStyle: 'full',
      height: 1,
      build: 1
    },
    /** 资源观测：已登记的可释放对象数，排查内存泄漏用 */
    tracked: 0
  })

  const host = ref(null)
  const modelUrl = ref(DEFAULT_MODEL)
  const sceneRef = ref(null)
  const asset = ref(null)
  const mgr = new ResourceManager()

  /** 外壳轨实例：与场景同生命周期，默认关闭（走既有 loadGuardianModel） */
  let loader = null
  /** 外壳轨事件退订句柄，卸载时逐一取消 */
  let offLoaderEvents = []
  /** 本次加载实际使用的轨道：loader / legacy，供埋点与灰度观测 */
  let track = 'legacy'
  /** 灰度命中原因：off / query / whitelist / percentage */
  let rolloutReason = 'off'

  let renderer = null
  let env = null
  let anim = null
  let rig = null
  /** 外观控制器：肤色 / 发色 / 服装 / 发型 / 身高体型 */
  let look = null
  let orbit = null
  /** 效果层运行时：与渲染上下文同生命周期，未配置效果时保持 null */
  let fx = null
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
  /** 嘴部当前是否由口型接管；false 时下一帧必须交还控制权（自然闭嘴） */
  let lipDriven = false
  /** 播放快照同步节流（毫秒） */
  let lastPlaybackAt = 0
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

  /** 外壳轨下载进度：过滤 init 阶段事件，映射到与既有轨一致的 8→80 区间 */
  function onLoaderProgress(payload) {
    if (payload?.phase === 'init') return
    const ratio = Number(payload?.ratio)
    if (!Number.isFinite(ratio)) return
    state.progress = Math.round(8 + Math.min(1, Math.max(0, ratio)) * 72)
  }

  function onLoaderFormatDetected(payload) {
    twinLog('loader', `格式判定 ${payload?.format || 'unknown'}`, { format: payload?.format })
  }

  function onLoaderError(payload) {
    // 外壳轨失败：错误码原样记录，供灰度告警聚合
    twinError('loader', `外壳轨加载失败：${payload?.code || 'UNKNOWN'}`, {
      code: payload?.code,
      message: payload?.message
    })
  }

  /** 退订外壳轨事件并卸载实例（dispose 不可逆，卸载后不再复用） */
  function disposeLoader() {
    offLoaderEvents.forEach((off) => off())
    offLoaderEvents = []
    if (loader) {
      loader.dispose()
      loader = null
    }
  }

  /** 记录灰度轨道指标；命中告警阈值时上报 error，便于发布期观测 */
  function reportRollout(metric) {
    twinLog('rollout', `轨道 ${metric.track} 加载${metric.ok ? '成功' : '失败'}`, metric)
    if (metric.track !== 'loader') return
    const alert = evaluateRolloutAlert(metric)
    if (alert) twinError('rollout', alert.message, { ...metric, rule: alert.rule, level: alert.level })
  }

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
    // 初始场景必须在 boot 前确定：机位与道具都在 boot 里按 state.scene 构建
    if (options.scene) state.scene = options.scene
    modelUrl.value = options.modelUrl || DEFAULT_MODEL

    // 灰度判定：显式开关优先，其次按规则（默认关闭）
    const rollout = resolveRolloutFlag(options.rollout, {
      subjectId: options.subjectId,
      query: options.query ?? safeLocationSearch()
    })
    const useLoaderTrack = options.useLoaderExtension === true || rollout.enabled
    track = useLoaderTrack ? 'loader' : 'legacy'
    rolloutReason = useLoaderTrack && rollout.enabled ? rollout.reason : useLoaderTrack ? 'force' : 'off'

    if (useLoaderTrack) {
      loader = createLoaderExtension({
        url: modelUrl.value,
        config: {
          downloadTimeout: options.timeout,
          parseTimeout: options.timeout,
          enableVrm: true,
          allowFallback: true
        },
        fetchImpl: options.fetchImpl,
        signal: options.signal
      })
      await loader.init()
      offLoaderEvents = [
        loader.bus.on(LOADER_EVENTS.PROGRESS, onLoaderProgress),
        loader.bus.on(LOADER_EVENTS.FORMAT_DETECTED, onLoaderFormatDetected),
        loader.bus.on(LOADER_EVENTS.ERROR, onLoaderError)
      ]
      twinLog('runtime', '外壳轨已启用', { url: modelUrl.value, reason: rolloutReason })
    }

    const maxAttempts = Number(options.maxAttempts) > 0 ? Number(options.maxAttempts) : MAX_ATTEMPTS
    let lastError = null
    const startedAt = Date.now()

    for (let attempt = 1; attempt <= maxAttempts; attempt++) {
      state.attempt = attempt
      twinStage('download', attempt > 1 ? 'retry' : 'start', {
        url: modelUrl.value,
        attempt,
        maxAttempts,
        track
      })
      try {
        const loaded = await boot(options)
        state.loading = false
        state.ready = true
        state.tracked = mgr.size
        twinStage('download', 'ok', { attempt, bytes: loaded.meta.bytes, ms: loaded.meta.elapsedMs, track })
        reportRollout({
          track,
          reason: rolloutReason,
          ok: true,
          elapsedMs: loaded.meta.elapsedMs,
          bytes: loaded.meta.bytes,
          format: loaded.meta.format,
          attempt
        })
        return loaded
      } catch (error) {
        lastError = error
        // 本次尝试的 renderer / 模型 / 观察器全部回收，避免重试叠加显存与 canvas；
        // 外壳轨实例保留，重试复用（其 dispose 不可逆）
        cleanupRuntime({ keepLoader: true })
        twinStage(stageOf(error), 'fail', {
          attempt,
          code: error?.code,
          message: error?.message,
          track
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
    reportRollout({
      track,
      reason: rolloutReason,
      ok: false,
      elapsedMs: Date.now() - startedAt,
      code: lastError?.code,
      attempt: maxAttempts
    })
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
      // 软阴影：three r187 已移除 PCFSoft，改用 PCF + scene-config 的 radius/mapSize 控制柔和度
      renderer.shadowMap.enabled = true
      renderer.shadowMap.type = PCFShadowMap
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
    // 双轨：外壳轨走事件进度（见 onLoaderProgress），既有轨走回调进度，公式一致
    const loaded = loader
      ? await loader.loadModel(modelUrl.value, { resourceManager: mgr, signal: options.signal })
      : await loadGuardianModel(modelUrl.value, mgr, {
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
    // 光照参数：曝光 / PBR 环境贴图（PMREM + RoomEnvironment）在配置就位后再应用
    if (env.lighting) {
      renderer.toneMappingExposure = env.lighting.exposure
      env.applyEnvironment(renderer, env.lighting.environment)
    }

    asset.value = markRaw(loaded)
    // 记录模型原始变换：场景配置里的 character 位移 / 转向以它为基准叠加，
    // 避免切换「坐姿对话」等场景后回不到原位
    asset.value.baseTransform = {
      position: loaded.model.position.clone(),
      rotationY: loaded.model.rotation.y
    }
    env.scene.add(loaded.model)
    applyModelRendering(loaded.model, renderer)
    applyCharacterTransform(state.scene)
    look = new AppearanceController(loaded.model)
    look.apply(state.appearance)
    const clips = normalizeClips(loaded.clips)
    rig = new RigController(
      loaded.model,
      modelUrl.value.includes(GUARDIAN_B_MODEL) ? { basePose: GUARDIAN_B_BASE_POSE } : {}
    )
    anim = new AnimationController(loaded.model, clips)
    anim.setRig(rig)
    anim.setReduced(reducedMotion.value)

    const camera = new PerspectiveCamera(42, host.value.clientWidth / host.value.clientHeight, 0.1, 50)
    const framing = cameraFraming()
    camera.position.copy(framing.position)
    orbit = new OrbitCamera(camera, renderer.domElement, {
      target: framing.target,
      minDistance: framing.minDistance,
      maxDistance: framing.maxDistance,
      minPolar: framing.minPolar,
      maxPolar: framing.maxPolar
    })

    // 效果层：相机 / 观察器 / 渲染器就绪后按当前场景装载，失败只降级不阻断渲染
    mountEffects()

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
    // 口型：先写入 FaceController，再让 animationController 在同一帧合成面部。
    // 写在 anim.update 之后会让口型永远慢一帧（约 16ms），快速起音时肉眼可见。
    // 仅在「状态为 speaking 且确实有音频在驱动」时接管嘴部；
    // lipActive 一旦为 false（暂停 / 打断 / 播报结束），立即交还控制权，
    // 由 FaceController 把嘴平滑收回自然闭合。
    if (state.character.state === 'speaking' && lipActive.value) {
      anim?.setLipSync(lipViseme.value, lipLevel.value, true)
      lipDriven = true
      if (Date.now() - lastLipLogAt > 1500) {
        lastLipLogAt = Date.now()
        twinLog('state', '口型跟随 lipLevel', {
          lipLevel: Number(lipLevel.value.toFixed(3)),
          viseme: lipViseme.value
        })
      }
    } else if (lipDriven) {
      anim?.clearLipSync()
      lipDriven = false
    }
    anim?.update(dt)
    orbit?.update(dt)
    // 效果层每帧驱动：内部已按效果隔离异常，这里再兜一层，避免帧循环被打断
    try {
      fx?.update(dt)
    } catch (error) {
      twinError('effects', `效果层帧更新异常：${error?.message || error}`, {})
    }
    syncPlayback()
    renderer.render(sceneRef.value, camera)
  }

  /** 播放快照节流同步到响应式状态：控制条每 120ms 刷新一次即可，不必每帧触发 Vue 更新 */
  function syncPlayback(force = false) {
    if (!anim) return
    const now = Date.now()
    if (!force && now - lastPlaybackAt < 120) return
    lastPlaybackAt = now
    Object.assign(state.playback, anim.getPlaybackState())
  }

  /** 渲染相机由 orbit 持有，这里只做取用，避免重复持有第二份引用 */
  function currentCamera() {
    return orbit?.camera
  }

  /**
   * 效果层上下文：相机 / 渲染器 / 场景 / 容器 / 观察器齐备后才有意义。
   * scene 与 root 都指向渲染场景（模型与灯光都挂在里面）；
   * annotation 需要 container 作为 HTML overlay 的挂载点，roam 需要 orbit 判断平移目标。
   */
  function effectsContext() {
    return {
      scene: sceneRef.value,
      camera: currentCamera(),
      renderer,
      root: sceneRef.value,
      container: host.value,
      orbit
    }
  }

  /** 卸载效果层：释放效果实例与数据通道，句柄置空；异常只记录，不影响场景回收 */
  function disposeEffects() {
    if (!fx) return
    try {
      fx.dispose()
    } catch (error) {
      twinError('effects', `效果层释放异常：${error?.message || error}`, {})
    }
    fx = null
  }

  /**
   * 按当前场景装载效果层。
   * 先卸载旧实例，避免切换场景时材质 / 裁剪面 / DOM overlay 跨场景残留；
   * 场景未就绪（env / renderer / 相机缺失）时跳过，等 boot 完成后再挂。
   * 任何异常只记录并降级为「无效果」，不阻断渲染。
   */
  function mountEffects() {
    disposeEffects()
    if (!env || !renderer || !currentCamera()) return null
    const config = sceneConfig?.scenes?.[state.scene]?.effects
    if (!config || config.enabled === false) return null
    try {
      fx = new EffectRuntime({
        tier: config.tier || 'auto',
        env: { ...collectEnv(), reduceMotion: reducedMotion.value },
        context: effectsContext()
      })
      // timeline 通过 context.runtime 读写时刻，指向运行时自身
      fx.registry.setContext({ runtime: fx })
      const result = fx.load(config)
      twinLog('effects', '场景效果装载完成', { scene: state.scene, ...result })
      return result
    } catch (error) {
      fx = null
      twinError('effects', `场景效果装载失败，已降级：${error?.message || error}`, { scene: state.scene })
      return null
    }
  }

  /** 效果层状态快照：供诊断与验收排查；未挂载返回 null */
  function getEffectsStatus() {
    return fx ? fx.status() : null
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

  /**
   * 回收本次启动产生的运行时（渲染器 / 模型 / 观察器 / DOM canvas）。
   * @param {{keepLoader?: boolean}} [options] 重试回收时保留外壳轨实例，避免 dispose 后不可逆
   */
  function cleanupRuntime(options = {}) {
    stop()
    // 效果层先释放：恢复材质 / 裁剪面、移除 HTML overlay，避免随场景一起被回收
    disposeEffects()
    io?.disconnect()
    ro?.disconnect()
    io = null
    ro = null
    orbit?.dispose()
    orbit = null
    anim?.dispose()
    anim = null
    // 外观控制器只持有材质引用，先于模型释放，避免后续 apply 写到已释放材质
    look?.dispose()
    look = null
    // 场景回收后口型接管标志必须复位，否则重建后会误判为「仍由口型驱动」
    lipDriven = false
    rig?.dispose()
    rig = null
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
    if (!options.keepLoader) disposeLoader()
  }

  function reset() {
    cleanupRuntime()
    track = 'legacy'
    rolloutReason = 'off'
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
      playback: {
        clip: '',
        time: 0,
        duration: 0,
        progress: 0,
        speed: 1,
        loop: 'repeat',
        paused: false,
        playing: false,
        reduced: false,
        sequence: null
      },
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
    applyCharacterTransform(scene)
    reframeCamera()
    // 切换场景后按新场景配置重载效果，避免旧效果跨场景残留
    mountEffects()
  }

  /**
   * 按场景配置的 character 块摆放人物：
   * 坐姿对话等场景会把整体下沉，靠桌面遮住下半身来还原「坐着对话」的构图。
   * @param {string} mode
   */
  function applyCharacterTransform(mode) {
    const model = asset.value?.model
    if (!model) return
    const base = asset.value?.baseTransform
    const cfg = sceneConfig?.scenes?.[mode]?.character
    const pos = Array.isArray(cfg?.position) ? cfg.position : [0, 0, 0]
    const rotY = Number.isFinite(cfg?.rotationY) ? cfg.rotationY : 0
    model.position.set(
      (base?.position.x || 0) + (Number.isFinite(pos[0]) ? pos[0] : 0),
      (base?.position.y || 0) + (Number.isFinite(pos[1]) ? pos[1] : 0),
      (base?.position.z || 0) + (Number.isFinite(pos[2]) ? pos[2] : 0)
    )
    model.rotation.y = (base?.rotationY || 0) + (rotY * Math.PI) / 180
  }

  /**
   * 按当前场景配置计算机位。
   * 常规场景：全身取景（脚底 y=0，目标在躯干中段，距离按身高推算）；
   * 配置了 camera.target + camera.distance 时改用绝对机位（坐姿近景）。
   */
  function cameraFraming() {
    const cam = pickCamera(sceneConfig, state.scene)
    const frame = asset.value.frame
    const distance = Number.isFinite(cam.distance)
      ? cam.distance
      : Math.max(frame.height * cam.distanceHeight, frame.radius * cam.distanceRadius)
    const hasTarget = Array.isArray(cam.target) && cam.target.length === 3
    const target = hasTarget
      ? new Vector3(cam.target[0], cam.target[1], cam.target[2])
      : new Vector3(frame.center.x, frame.center.y + frame.height * cam.targetYOffset, frame.center.z)
    const position = hasTarget
      ? new Vector3(
          target.x + distance * 0.28,
          target.y + (Number.isFinite(cam.lift) ? cam.lift : 0),
          target.z + distance
        )
      : new Vector3(
          frame.center.x + distance * 0.32,
          frame.center.y + frame.height * 0.26,
          frame.center.z + distance
        )
    return {
      position,
      target,
      minDistance: Math.max(frame.height * cam.minDistance, 0.8),
      maxDistance: Math.max(frame.height * cam.maxDistance, 4.5),
      minPolar: cam.minPolar,
      maxPolar: Math.PI / 2 + cam.maxPolarExtra
    }
  }

  /** 切场景后重新取景：坐姿近景与全身场景机位不同，不能沿用旧机位 */
  function reframeCamera() {
    const camera = currentCamera()
    if (!camera || !orbit || !asset.value?.frame) return
    const framing = cameraFraming()
    camera.position.copy(framing.position)
    orbit.target.copy(framing.target)
    orbit.minDistance = framing.minDistance
    orbit.maxDistance = framing.maxDistance
    orbit.minPolar = framing.minPolar
    orbit.maxPolar = framing.maxPolar
    const offset = framing.position.clone().sub(framing.target)
    orbit.radius = offset.length()
    orbit.theta = Math.atan2(offset.x, offset.z)
    orbit.phi = Math.acos(Math.min(1, Math.max(-1, offset.y / orbit.radius)))
    // 复位基准同步到新场景，否则「复位镜头」会把画面拉回上一个场景的机位
    orbit.home = {
      radius: orbit.radius,
      theta: orbit.theta,
      phi: orbit.phi,
      target: framing.target.clone()
    }
  }

  /* ---------------- 外观定制（肤色 / 发色 / 服装 / 发型 / 身高体型） ---------------- */

  /**
   * 应用外观参数（部分更新）。未加载完成时只记录状态，下次就绪后自动生效。
   * @param {Record<string, any>} patch
   */
  function setAppearance(patch = {}) {
    Object.assign(state.appearance, patch)
    look?.apply(patch)
    return getAppearance()
  }

  /** 外观快照（含模型实际具备的分组，供页面只渲染可用项） */
  function getAppearance() {
    if (look) return look.getState()
    return { ...state.appearance, available: [] }
  }

  /** 恢复默认外观 */
  function resetAppearance() {
    Object.assign(state.appearance, {
      skin: '#ffffff',
      hair: '#ffffff',
      outfit: '#ffffff',
      hairStyle: 'full',
      height: 1,
      build: 1
    })
    return look?.reset() || getAppearance()
  }

  /** 截取当前画面（PNG data URL）；渲染器未就绪时返回空串 */
  function captureFrame() {
    if (!renderer || !sceneRef.value) return ''
    const camera = currentCamera()
    if (!camera) return ''
    try {
      // 立即重绘一帧再取像素：避免把上一帧或空缓冲导出去
      renderer.render(sceneRef.value, camera)
      return renderer.domElement.toDataURL('image/png')
    } catch (error) {
      twinError('runtime', `截图失败：${error?.message || error}`, {})
      return ''
    }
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

  /* ---------------- 面部控制（Face Lab / 业务侧按需调用） ---------------- */

  /**
   * 直接驱动口型。传 speaking=false 表示结束播报，嘴部交还给 FaceController 收回闭合。
   * @param {string} viseme REST/MBP/A/I/U/O/FV/OTHER
   * @param {number} level 0~1
   * @param {boolean} [speaking]
   */
  function setLipSync(viseme, level, speaking = true) {
    if (!anim) return
    anim.setLipSync(viseme, level, speaking)
    lipDriven = speaking && level > 0
  }

  /** 结束口型驱动并交还控制权 */
  function clearLipSync() {
    lipDriven = false
    anim?.clearLipSync()
  }

  function setBlink(value) {
    anim?.setBlink(value)
  }

  function setAutoBlink(value) {
    anim?.setAutoBlink(value)
  }

  /** 面部控制器实例（Face Lab 手动调试用；生产页面不直接调用） */
  function getFaceController() {
    return anim?.face || null
  }

  /** 面部分量快照：可用键、缺失键、当前权重、表情与口型状态 */
  function getFaceState() {
    return anim?.getFaceState() || null
  }

  /* ---------------- 播放控制（展示页控制条 / 业务侧按需调用） ---------------- */

  /** 播放指定 clip；未加载完成或减少动效时返回 false，不抛错 */
  function playAnimation(name, options) {
    const ok = anim?.play(name, options) ?? false
    syncPlayback(true)
    return ok
  }

  function pauseAnimation() {
    const ok = anim?.pause() ?? false
    syncPlayback(true)
    return ok
  }

  function resumeAnimation() {
    const ok = anim?.resume() ?? false
    syncPlayback(true)
    return ok
  }

  function toggleAnimation() {
    const ok = anim?.toggle() ?? false
    syncPlayback(true)
    return ok
  }

  /** 跳转到指定秒数（暂停态也立即生效） */
  function seekAnimation(seconds) {
    const time = anim?.seek(seconds) ?? 0
    syncPlayback(true)
    return time
  }

  function seekAnimationRatio(ratio) {
    const time = anim?.seekRatio(ratio) ?? 0
    syncPlayback(true)
    return time
  }

  function setAnimationSpeed(speed) {
    const value = anim?.setSpeed(speed) ?? state.playback.speed
    syncPlayback(true)
    return value
  }

  function setAnimationLoopMode(mode) {
    const value = anim?.setLoopMode(mode) ?? state.playback.loop
    syncPlayback(true)
    return value
  }

  /**
   * 多段动作顺序播放，段间自动淡入淡出；播完自动回到 idle。
   * @param {Array<string|{clip: string, fade?: number}>} list
   */
  function playAnimationSequence(list, options = {}) {
    if (!anim) return false
    const ok = anim.playSequence(list, {
      ...options,
      onEnd: () => {
        // 序列结束回到常态呼吸，避免停在最后一段的定格姿势
        anim?.setState('idle')
        state.character.state = 'idle'
        syncPlayback(true)
        options.onEnd?.()
      }
    })
    syncPlayback(true)
    return ok
  }

  function getPlaybackState() {
    if (anim) return anim.getPlaybackState()
    return { ...state.playback }
  }

  /* ---------------- 骨骼实时驱动 ---------------- */

  /** 语义姿态：headYaw / headPitch / jawOpen / leftArmForward / leftElbow …（0~1） */
  function setRigPose(pose) {
    rig?.pose(pose)
  }

  function resetRigPose() {
    rig?.reset()
  }

  function setJawOpen(value) {
    rig?.setJawOpen(value)
  }

  /** 骨架与权重体检结果（验收排查用；无骨架时为 null） */
  function getRigInfo() {
    if (!rig) return null
    return {
      available: rig.available,
      joints: rig.jointCount,
      missing: rig.missingBones,
      weights: rig.weightStats
    }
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
    getEffectsStatus,
    setFinger,
    setJoint,
    setHandPose,
    resetJoints,
    // 面部控制
    setLipSync,
    clearLipSync,
    setBlink,
    setAutoBlink,
    getFaceController,
    getFaceState,
    // 外观定制
    setAppearance,
    getAppearance,
    resetAppearance,
    captureFrame,
    // 播放控制
    playAnimation,
    pauseAnimation,
    resumeAnimation,
    toggleAnimation,
    seekAnimation,
    seekAnimationRatio,
    setAnimationSpeed,
    setAnimationLoopMode,
    playAnimationSequence,
    getPlaybackState,
    // 骨骼实时驱动
    setRigPose,
    resetRigPose,
    setJawOpen,
    getRigInfo,
    destroy
  }
}

/** 模型渲染属性：投影 / 受影 / 贴图各向异性（4K 贴图斜视时不糊） */
function applyModelRendering(model, renderer) {
  const maxAnisotropy = renderer?.capabilities?.getMaxAnisotropy?.() || 1
  const anisotropy = Math.min(maxAnisotropy, 8)
  const textureKeys = ['map', 'normalMap', 'roughnessMap', 'metalnessMap', 'emissiveMap', 'alphaMap']
  model.traverse((item) => {
    if (!item.isMesh) return
    item.castShadow = true
    item.receiveShadow = true
    const list = Array.isArray(item.material) ? item.material : [item.material]
    list.forEach((material) => {
      if (!material) return
      textureKeys.forEach((key) => {
        const texture = material[key]
        if (!texture) return
        texture.anisotropy = anisotropy
        texture.needsUpdate = true
      })
      material.needsUpdate = true
    })
  })
}

/**
 * clip 时间轴归零：Blender 导出首帧在 1/24s，不归零会让每轮循环多停一帧。
 * 名称保持与原 clip 一致，状态映射不受影响。
 */
function normalizeClips(clips) {
  const out = {}
  Object.entries(clips || {}).forEach(([name, clip]) => {
    out[name] = normalizeClipTiming(clip)
  })
  return out
}

function delay(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

/** 读取当前 URL 查询串，供灰度规则判定；非浏览器环境返回空串 */
function safeLocationSearch() {
  try {
    return typeof window !== 'undefined' && window.location ? window.location.search || '' : ''
  } catch {
    return ''
  }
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
