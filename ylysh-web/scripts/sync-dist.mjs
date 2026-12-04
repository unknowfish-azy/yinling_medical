import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

// 把前端构建产物同步到 Spring Boot 的静态目录，避免 8080 继续提供上一次的旧页面。
const webRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const dist = path.join(webRoot, 'dist')
const target = path.resolve(webRoot, '../src/main/resources/static')

if (!fs.existsSync(path.join(dist, 'index.html'))) {
  console.error('[sync] dist/index.html 不存在，请先执行 vite build')
  process.exit(1)
}

// 只清理构建产物，icons 等 public 资源会在下一步从 dist 重新复制
for (const name of ['assets', 'index.html', 'manifest.webmanifest', 'sw.js', 'icons']) {
  fs.rmSync(path.join(target, name), { recursive: true, force: true })
}
fs.cpSync(dist, target, { recursive: true })
console.log('[sync] dist -> src/main/resources/static 完成')

// IDEA 直接用 target/classes 作为 classpath 运行时，会从这个目录读静态资源，
// 只同步 src 的话 8080 仍然返回旧页面，这里一并覆盖一份。
const runtimeTarget = path.resolve(webRoot, '../target/classes/static')
if (fs.existsSync(path.dirname(runtimeTarget))) {
  fs.rmSync(runtimeTarget, { recursive: true, force: true })
  fs.cpSync(dist, runtimeTarget, { recursive: true })
  console.log('[sync] dist -> target/classes/static 完成')
}
