#!/usr/bin/env node
/**
 * 启动器调用示例（Node.js 18+，跨平台）
 *
 * 覆盖：基础调用、带参数调用、异步调用、错误捕获、结果校验。
 *
 * 运行前提：
 *   1. JDK 17+，JAVA_HOME 正确
 *   2. 已构建 target/yinling-medguard-1.0.0-SNAPSHOT.jar
 *   3. 已按 scripts/env.example 配置真实凭据
 *
 * 用法：
 *   node scripts/examples/call_start.mjs
 *   node scripts/examples/call_start.mjs --env-file /etc/ylysh/prod.env --timeout 180
 *   node scripts/examples/call_start.mjs --async
 *   node scripts/examples/call_start.mjs --skip-db-check
 */
import { spawn, spawnSync } from 'node:child_process';
import { existsSync } from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import process from 'node:process';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const START_PS1 = path.join(ROOT, 'scripts', 'start-app.ps1');
const START_SH = path.join(ROOT, 'scripts', 'start-app.sh');
const JAR = path.join(ROOT, 'target', 'yinling-medguard-1.0.0-SNAPSHOT.jar');
const DEFAULT_ENV = path.join(ROOT, 'scripts', 'env');

const EXIT_MEANING = {
  1: '配置缺失或占位符未替换（检查 env 文件）',
  2: 'JDK / jar / 端口等依赖问题',
  3: '数据库连接或账号密码错误',
  4: '进程启动失败（查看 logs/app-*.out.log）',
};

/** 解析命令行参数（无第三方依赖） */
function parseArgs(argv) {
  const args = {
    envFile: DEFAULT_ENV,
    timeout: 120,
    build: false,
    skipDbCheck: false,
    asyncMode: false,
    healthUrl: 'http://127.0.0.1:8080/actuator/health',
  };
  for (let i = 0; i < argv.length; i += 1) {
    const item = argv[i];
    if (item === '--env-file') { args.envFile = argv[++i]; }
    else if (item === '--timeout') { args.timeout = Number(argv[++i]); }
    else if (item === '--build') { args.build = true; }
    else if (item === '--skip-db-check') { args.skipDbCheck = true; }
    else if (item === '--async') { args.asyncMode = true; }
    else if (item === '--health-url') { args.healthUrl = argv[++i]; }
    else { throw new Error(`未知参数：${item}`); }
  }
  return args;
}

/** Windows 优先使用 pwsh 7，回退到系统自带 powershell 5.1 */
function pickPowerShell() {
  const probe = spawnSync('pwsh', ['-NoProfile', '-Command', 'exit 0'], { encoding: 'utf8' });
  return probe.status === 0 ? 'pwsh' : 'powershell';
}

/** 按平台构造启动命令：Windows 走 ps1，其余走 sh */
function buildCommand(args) {
  if (process.platform === 'win32') {
    const cmd = ['-NoProfile', '-File', START_PS1, '-EnvFile', args.envFile,
      '-StartupTimeout', String(args.timeout)];
    if (args.build) cmd.push('-Build');
    if (args.skipDbCheck) cmd.push('-SkipDbCheck');
    return { file: pickPowerShell(), args: cmd };
  }
  const cmd = [START_SH, '--env-file', args.envFile, '--timeout', String(args.timeout)];
  if (args.build) cmd.push('--build');
  if (args.skipDbCheck) cmd.push('--skip-db-check');
  return { file: 'bash', args: cmd };
}

/** 调用前检查：配置、产物、JDK 版本 */
function preflight(args) {
  if (!existsSync(args.envFile)) throw new Error(`配置文件不存在：${args.envFile}`);
  if (!existsSync(JAR)) console.warn('[warn] 未找到 jar，将依赖 --build 现场打包');
  const result = spawnSync('java', ['-version'], { encoding: 'utf8' });
  if (result.error) throw new Error('未找到 java，请安装 JDK 17 并设置 JAVA_HOME');
  const versionText = `${result.stderr || result.stdout}`;
  const major = Number((versionText.match(/"(\d+)/) || [])[1] || 0);
  if (major < 17) throw new Error(`需要 JDK 17+，当前：${versionText.split('\n')[0]}`);
  console.log(`[check] Java ${major}，配置：${args.envFile}`);
}

/** 结果校验：轮询 /actuator/health，要求 status=UP */
function checkHealth(url, retries = 10) {
  return new Promise((resolve) => {
    const attempt = (left) => {
      const req = http.get(url, { timeout: 2000 }, (res) => {
        let body = '';
        res.on('data', (chunk) => { body += chunk; });
        res.on('end', () => {
          try {
            if (JSON.parse(body).status === 'UP') {
              console.log(`[ok] 健康检查通过：${url}`);
              resolve(true);
              return;
            }
          } catch { /* 响应不是 JSON，按失败处理 */ }
          if (left > 1) setTimeout(() => attempt(left - 1), 1000);
          else resolve(false);
        });
      });
      req.on('error', () => {
        if (left > 1) setTimeout(() => attempt(left - 1), 1000);
        else resolve(false);
      });
      req.on('timeout', () => req.destroy());
    };
    attempt(retries);
  });
}

/** 同步调用：阻塞等待启动器结束 */
function runSync(args) {
  const cmd = buildCommand(args);
  console.log(`[run] ${cmd.file} ${cmd.args.join(' ')}`);
  const result = spawnSync(cmd.file, cmd.args, {
    cwd: ROOT,
    encoding: 'utf8',
    timeout: (args.timeout + 60) * 1000, // 兜底超时，避免挂死
  });
  if (result.stdout) process.stdout.write(result.stdout);
  if (result.stderr) process.stderr.write(result.stderr);
  if (result.error && result.error.code === 'ETIMEDOUT') {
    console.error('[错误] 启动脚本执行超时');
    return 4;
  }
  const code = result.status ?? 1;
  if (code !== 0) {
    console.error(`[错误] 退出码 ${code}：${EXIT_MEANING[code] || '未知错误'}`);
    return code;
  }
  return 0;
}

/** 异步调用：流式转发输出，适合长期驻留的调度进程 */
function runAsync(args) {
  return new Promise((resolve) => {
    const cmd = buildCommand(args);
    console.log(`[async] ${cmd.file} ${cmd.args.join(' ')}`);
    const child = spawn(cmd.file, cmd.args, { cwd: ROOT, stdio: ['ignore', 'pipe', 'pipe'] });
    child.stdout.on('data', (chunk) => process.stdout.write(`[app] ${chunk}`));
    child.stderr.on('data', (chunk) => process.stderr.write(`[app] ${chunk}`));

    const killer = setTimeout(() => {
      console.error('[错误] 异步启动超时，终止子进程');
      child.kill('SIGTERM');
      resolve(4);
    }, (args.timeout + 60) * 1000);

    child.on('error', (err) => {
      clearTimeout(killer);
      console.error(`[错误] 无法启动子进程：${err.message}`);
      resolve(2);
    });
    child.on('close', (code) => {
      clearTimeout(killer);
      if (code !== 0) {
        console.error(`[错误] 退出码 ${code}：${EXIT_MEANING[code] || '未知错误'}`);
        resolve(code ?? 1);
        return;
      }
      resolve(0);
    });
  });
}

async function main() {
  try {
    const args = parseArgs(process.argv.slice(2));
    preflight(args);
    const code = args.asyncMode ? await runAsync(args) : runSync(args);
    if (code !== 0) return code;
    return (await checkHealth(args.healthUrl)) ? 0 : 4;
  } catch (err) {
    console.error(`[错误] ${err.message}`);
    return 1;
  }
}

main().then((code) => process.exit(code));

// 预期输出（成功）：
// [check] Java 17，配置：.../scripts/env
// [run] powershell -NoProfile -File .../start-app.ps1 ...
// ==> 1/8 加载环境变量
//     DB_OK MySQL 8.0.x / ylysh_db
//     服务已就绪：http://127.0.0.1:8080
// [ok] 健康检查通过：http://127.0.0.1:8080/actuator/health