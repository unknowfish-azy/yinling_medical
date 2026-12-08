/**
 * 轻量环绕镜头：拖拽旋转 + 滚轮/双指缩放 + 自动旋转。
 *
 * 不用 three 的 OrbitControls：展示页要按场景限制俯仰与距离（家庭场景不让
 * 用户钻到地板下），自己维护球面坐标更直观，也少一层依赖。
 */
export class OrbitCamera {
  constructor(camera, dom, options = {}) {
    this.camera = camera
    this.dom = dom
    this.target = options.target?.clone() || camera.position.clone().setY(0)
    this.minDistance = options.minDistance ?? 1.2
    this.maxDistance = options.maxDistance ?? 5
    this.minPolar = options.minPolar ?? 0.15
    this.maxPolar = options.maxPolar ?? Math.PI / 2 - 0.05
    this.autoRotate = false
    this.rotateSpeed = 0.008
    this.zoomSpeed = 0.0015
    this.idleSpeed = 0.12

    this.pointers = new Map()
    this.pinchDistance = 0
    this.dragging = false

    const offset = camera.position.clone().sub(this.target)
    this.radius = offset.length()
    this.theta = Math.atan2(offset.x, offset.z)
    this.phi = Math.acos(Math.min(1, Math.max(-1, offset.y / this.radius)))
    this.home = { radius: this.radius, theta: this.theta, phi: this.phi, target: this.target.clone() }

    this.onPointerDown = this.onPointerDown.bind(this)
    this.onPointerMove = this.onPointerMove.bind(this)
    this.onPointerUp = this.onPointerUp.bind(this)
    this.onWheel = this.onWheel.bind(this)

    dom.addEventListener('pointerdown', this.onPointerDown)
    dom.addEventListener('pointermove', this.onPointerMove)
    dom.addEventListener('pointerup', this.onPointerUp)
    dom.addEventListener('pointercancel', this.onPointerUp)
    dom.addEventListener('wheel', this.onWheel, { passive: false })
    dom.style.touchAction = 'none'
  }

  onPointerDown(event) {
    this.dom.setPointerCapture?.(event.pointerId)
    this.pointers.set(event.pointerId, { x: event.clientX, y: event.clientY })
    this.dragging = true
    if (this.pointers.size === 2) this.pinchDistance = this.currentPinch()
  }

  onPointerMove(event) {
    const prev = this.pointers.get(event.pointerId)
    if (!prev) return
    const dx = event.clientX - prev.x
    const dy = event.clientY - prev.y
    this.pointers.set(event.pointerId, { x: event.clientX, y: event.clientY })

    if (this.pointers.size === 1) {
      this.theta -= dx * this.rotateSpeed
      this.phi = this.clamp(this.phi - dy * this.rotateSpeed, this.minPolar, this.maxPolar)
    } else if (this.pointers.size === 2) {
      const next = this.currentPinch()
      if (this.pinchDistance > 0 && next > 0) {
        this.radius = this.clamp(this.radius * (this.pinchDistance / next), this.minDistance, this.maxDistance)
      }
      this.pinchDistance = next
    }
  }

  onPointerUp(event) {
    this.pointers.delete(event.pointerId)
    this.dragging = this.pointers.size > 0
    this.pinchDistance = 0
  }

  onWheel(event) {
    event.preventDefault()
    this.radius = this.clamp(
      this.radius * (1 + event.deltaY * this.zoomSpeed),
      this.minDistance,
      this.maxDistance
    )
  }

  currentPinch() {
    const list = [...this.pointers.values()]
    if (list.length < 2) return 0
    return Math.hypot(list[0].x - list[1].x, list[0].y - list[1].y)
  }

  clamp(value, min, max) {
    return Math.min(max, Math.max(min, value))
  }

  reset() {
    this.radius = this.home.radius
    this.theta = this.home.theta
    this.phi = this.home.phi
    this.target.copy(this.home.target)
  }

  update(dt) {
    if (this.autoRotate && !this.dragging) this.theta += this.idleSpeed * dt
    const sinPhi = Math.sin(this.phi)
    this.camera.position.set(
      this.target.x + this.radius * sinPhi * Math.sin(this.theta),
      this.target.y + this.radius * Math.cos(this.phi),
      this.target.z + this.radius * sinPhi * Math.cos(this.theta)
    )
    this.camera.lookAt(this.target)
  }

  dispose() {
    const dom = this.dom
    dom.removeEventListener('pointerdown', this.onPointerDown)
    dom.removeEventListener('pointermove', this.onPointerMove)
    dom.removeEventListener('pointerup', this.onPointerUp)
    dom.removeEventListener('pointercancel', this.onPointerUp)
    dom.removeEventListener('wheel', this.onWheel)
    dom.style.touchAction = ''
  }
}
