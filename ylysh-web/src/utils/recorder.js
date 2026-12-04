/**
 * 浏览器端录音：按住说话，松手得到 16kHz / 单声道 / 16bit 的 WAV Blob。
 * 华为云 SIS 一句话识别支持的格式是 wav / mp3 等，浏览器 MediaRecorder 输出的 webm 不被支持，
 * 因此这里用 Web Audio 采集 PCM 自行编码成 WAV。
 */
const TARGET_SAMPLE_RATE = 16000

export async function startRecording() {
  if (!navigator.mediaDevices?.getUserMedia) {
    throw new Error('当前浏览器不支持录音，请换用 Chrome / Edge')
  }
  const stream = await navigator.mediaDevices.getUserMedia({
    audio: {
      channelCount: 1,
      echoCancellation: true,
      noiseSuppression: true,
      // 老人说话轻、离麦克风远：自动增益把音量拉齐，ASR 才不会只识别到半句
      autoGainControl: true
    },
    video: false
  })

  const AudioCtx = window.AudioContext || window.webkitAudioContext
  const ctx = new AudioCtx()
  const source = ctx.createMediaStreamSource(stream)
  const processor = ctx.createScriptProcessor(4096, 1, 1)
  // 用 0 增益节点静音输出，避免采集时外放产生回声
  const mute = ctx.createGain()
  mute.gain.value = 0

  const chunks = []
  processor.onaudioprocess = (event) => {
    chunks.push(new Float32Array(event.inputBuffer.getChannelData(0)))
  }
  source.connect(processor)
  processor.connect(mute)
  mute.connect(ctx.destination)

  return {
    async stop() {
      processor.onaudioprocess = null
      processor.disconnect()
      source.disconnect()
      mute.disconnect()
      stream.getTracks().forEach((track) => track.stop())

      const sourceRate = ctx.sampleRate
      await ctx.close()

      const merged = mergeChunks(chunks)
      const pcm = sourceRate === TARGET_SAMPLE_RATE
        ? merged
        : resample(merged, sourceRate, TARGET_SAMPLE_RATE)
      return encodeWav(pcm, TARGET_SAMPLE_RATE)
    },

    cancel() {
      processor.onaudioprocess = null
      processor.disconnect()
      source.disconnect()
      mute.disconnect()
      stream.getTracks().forEach((track) => track.stop())
      ctx.close()
    }
  }
}

function mergeChunks(chunks) {
  const total = chunks.reduce((sum, c) => sum + c.length, 0)
  const merged = new Float32Array(total)
  let offset = 0
  for (const chunk of chunks) {
    merged.set(chunk, offset)
    offset += chunk.length
  }
  return merged
}

function resample(input, fromRate, toRate) {
  const ratio = fromRate / toRate
  const outputLength = Math.floor(input.length / ratio)
  const output = new Float32Array(outputLength)
  for (let i = 0; i < outputLength; i++) {
    const position = i * ratio
    const left = Math.floor(position)
    const right = Math.min(left + 1, input.length - 1)
    const weight = position - left
    output[i] = input[left] * (1 - weight) + input[right] * weight
  }
  return output
}

function encodeWav(samples, sampleRate) {
  const buffer = new ArrayBuffer(44 + samples.length * 2)
  const view = new DataView(buffer)

  writeString(view, 0, 'RIFF')
  view.setUint32(4, 36 + samples.length * 2, true)
  writeString(view, 8, 'WAVE')
  writeString(view, 12, 'fmt ')
  view.setUint32(16, 16, true)                    // fmt 块长度
  view.setUint16(20, 1, true)                     // PCM
  view.setUint16(22, 1, true)                     // 单声道
  view.setUint32(24, sampleRate, true)
  view.setUint32(28, sampleRate * 2, true)        // 字节率
  view.setUint16(32, 2, true)                     // 块对齐
  view.setUint16(34, 16, true)                    // 位深
  writeString(view, 36, 'data')
  view.setUint32(40, samples.length * 2, true)

  let offset = 44
  for (let i = 0; i < samples.length; i++, offset += 2) {
    const s = Math.max(-1, Math.min(1, samples[i]))
    view.setInt16(offset, s < 0 ? s * 0x8000 : s * 0x7fff, true)
  }
  return new Blob([view], { type: 'audio/wav' })
}

function writeString(view, offset, text) {
  for (let i = 0; i < text.length; i++) {
    view.setUint8(offset + i, text.charCodeAt(i))
  }
}
