/**
 * 3D 形象预览用的静态服务：以 ylysh-web 为根，端口 5199。
 * 为什么不用 vite dev：这里要的只是「原样把 three 的 ESM 和造型模块喂给浏览器」，
 * 用 importmap 指向 node_modules 就够了，不必起整套 dev server。
 *
 * 用法：node avatar3d-preview/server.cjs
 *      然后 node avatar3d-preview/shot.cjs（整页）/ head.cjs（头部特写）
 */
const http = require('http')
const fs = require('fs')
const path = require('path')
const root = path.resolve(__dirname, '..')
const types = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.mjs': 'text/javascript; charset=utf-8', '.css': 'text/css; charset=utf-8', '.json': 'application/json; charset=utf-8', '.png': 'image/png' }
http.createServer((req, res) => {
  const urlPath = decodeURIComponent((req.url || '/').split('?')[0])
  const file = path.join(root, urlPath)
  if (!file.startsWith(root)) { res.writeHead(403); res.end('forbidden'); return }
  fs.readFile(file, (err, data) => {
    if (err) { res.writeHead(404); res.end('not found'); return }
    res.writeHead(200, { 'Content-Type': types[path.extname(file)] || 'application/octet-stream' })
    res.end(data)
  })
}).listen(5199, () => console.log('ready'))
