import { onBeforeUnmount, reactive, readonly, ref } from 'vue'
import { ACESFilmicToneMapping, PerspectiveCamera, Vector3, WebGLRenderer } from 'three'
import { AnimationController } from '../three/guardianTwin/animationController'
import { EnvironmentController } from '../three/guardianTwin/environmentController'
import { OrbitCamera } from '../three/guardianTwin/orbitControls'
import { loadGuardianModel } from '../three/guardianTwin/modelLoader'
import { ResourceManager } from '../three/guardianTwin/resourceManager'
import { lipLevel } from './useLipSync'

const DEFAULT_MODEL = '/digital-human/elder-female.glb'

/**
 * 数字伙伴场景统一入口。
 *
 * 用法：`init(canvas, { scene: 'showcase' })` → `setState(twinState)` → `destroy()`。
 * 加载失败或 WebGL 不可用会把 `state.degraded` 置真，由 TwinFallback 接管，
 * 不影响用药确认、语音、SOS 等业务（V1.0 §1 红线 4）。
 */
export function useGuardianTwin() {
  const state = reactive({
    ready: false,
    degraded: false,
    error: '',
    scene: 'home',
    character: 'idle',
    expression: 'neutral',
    autoRotate: false
  })

  const host = ref(null)
  let mgr = null
  let env = null
  let anim = null
  let orbit = null
  let renderer = null
  let camera = null
  let raf = 0
  let lastTs = 0
  let observer = null
  let resizeObserver = null
  let reducedQuery = null
  let reducedHandler = null
  let reduced = false

  function resize() {
    if (!renderer || !camera || !host.value) return
    const w = host.value.clientWidth || 1
    const h = host.value.clientHeight || 1
    renderer.setSize(w, h, false)
    camera.aspect = w / h
    camera.updateProjectionMatrix()
  }

  function tick(ts) {
    raf = requestAnimationFrame(tick)
    const dt = lastTs ? Math.min(0.05, (ts - lastTs) / 1000) : 0
    lastTs = ts
    anim?.update(dt)
    env?.update(dt)
    if (state.character === 'speaking') anim?.setMouthOpen(lipLevel.value)
    orbit?.update(dt)
    renderer?.render(env.scene, camera)
  }

  function start() {
    if (raf) return
    lastTs = 0
    raf = requestAnimationFrame(tick)
  }

  function stop() {
    cancelAnimationFrame(raf)
    raf = 0
  }

  function applyFrame(frame) {
    const { center, height } = frame
    const target = new Vector3(center.x, height * 0.5, center.z)
    camera.position.set(target.x, target.y + height * 0.05, height * 1.9)
    camera.lookAt(target)
    orbit = new OrbitCamera(camera, renderer.domElement, {
      target,
      minDistance: height * 0.7,
      maxDistance: height * 3.2
    })
    orbit.autoRotate = state.autoRotate
  }

  async function init(canvas, options = {}) {
    host.value = canvas
    mgr = new ResourceManager()
    state.scene = options.scene === 'showcase' ? 'showcase' : 'home'
    state.degraded = false
    state.error = ''
    state.ready = false

    try {
      renderer = new WebGLRenderer({ antialias: true, alpha: true, powerPreference: 'low-power' })
      if (!renderer.getContext()) throw new Error('WebGL 不可用')
      renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2))
      renderer.toneMapping = ACESFilmicToneMapping
      renderer.toneMappingExposure = 1.05
      renderer.domElement.style.display = 'block'
      renderer.domElement.style.width = '100%'
      renderer.domElement.style.height = '100%'
      canvas.appendChild(renderer.domElement)

      camera = new PerspectiveCamera(32, 1, 0.1, 100)
      env = new EnvironmentController()
      env.setMode(state.scene)

      const asset = await loadGuardianModel(options.modelUrl || DEFAULT_MODEL, mgr)
      env.scene.add(asset.model)
      anim = new AnimationController(asset.model, asset.clips)
      anim.setReduced(reduced)

      applyFrame(asset.frame)
      resize()

      reducedQuery = window.matchMedia?.('(prefers-reduced-motion: reduce)')
      reduced = Boolean(reducedQuery?.matches)
      reducedHandler = (event) => {
        reduced = event.matches
        anim?.setReduced(reduced)
      }
      reducedQuery?.addEventListener?.('change', reducedHandler)

      resizeObserver = typeof ResizeObserver === 'function' ? new ResizeObserver(() => resize()) : null
      if (resizeObserver) resizeObserver.observe(canvas)

      observer =
        typeof IntersectionObserver === 'function'
          ? new IntersectionObserver(
              (entries) => (entries.some((entry) => entry.isIntersecting) ? start() : stop()),
              { threshold: 0.01 }
            )
          : null
      if (observer) observer.observe(canvas)
      else start()

      state.ready = true
      return { asset }
    } catch (error) {
      state.degraded = true
      state.error = error?.message || '3D 场景初始化失败'
      stop()
      return null
    }
  }

  /** 接收 twinState（已过 TwinEventBridge 校验），只取表现层字段 */
  function setState(next) {
    if (!next || !anim) return
    const character = next.character || {}
    if (character.state) {
      state.character = character.state
      anim.setState(character.state)
    }
    if (character.expression) {
      state.expression = character.expression
      anim.setExpression(character.expression)
    }
    if (next.environment?.mode) setScene(next.environment.mode)
  }

  function setScene(mode) {
    if (mode !== 'home' && mode !== 'showcase') return
    if (!env) return
    state.scene = mode
    env.setMode(mode)
  }

  function setExpression(name) {
    state.expression = name
    anim?.setExpression(name)
  }

  function toggleRotate() {
    state.autoRotate = !state.autoRotate
    if (orbit) orbit.autoRotate = state.autoRotate
  }

  function resetView() {
    orbit?.reset()
  }

  function destroy() {
    stop()
    observer?.disconnect()
    observer = null
    resizeObserver?.disconnect()
    resizeObserver = null
    if (reducedQuery && reducedHandler) reducedQuery.removeEventListener('change', reducedHandler)
    reducedQuery = null
    reducedHandler = null
    orbit?.dispose()
    orbit = null
    anim?.dispose()
    anim = null
    env?.dispose()
    env = null
    mgr?.dispose()
    mgr = null
    renderer?.forceContextLoss?.()
    renderer?.dispose()
    renderer?.domElement?.remove?.()
    renderer = null
    camera = null
    host.value = null
    state.ready = false
    state.degraded = false
  }

  onBeforeUnmount(destroy)

  return { state: readonly(state), init, setState, setScene, setExpression, toggleRotate, resetView, destroy }
}
