<script setup>
import { computed, nextTick, onBeforeUnmount, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { recognizeMedicineBox } from '../utils/ocr'

const props = defineProps({
  /** 控制弹窗显隐，支持 v-model */
  modelValue: { type: Boolean, default: false }
})

const emit = defineEmits(['update:modelValue', 'recognized'])

const visible = computed({
  get: () => props.modelValue,
  set: (value) => emit('update:modelValue', value)
})

const videoRef = ref(null)
const stream = ref(null)
const opening = ref(false)
const capturing = ref(false)
const cameraOn = computed(() => !!stream.value)

/** 打开电脑摄像头并绑定到 video */
async function openCamera() {
  if (stream.value || opening.value) return

  if (!navigator.mediaDevices?.getUserMedia) {
    ElMessage.error('当前浏览器不支持调用摄像头，请使用最新版 Chrome/Edge')
    return
  }

  opening.value = true
  try {
    const mediaStream = await navigator.mediaDevices.getUserMedia({ video: true })

    // 等待过程中弹窗可能已被关闭，需立即释放刚拿到的流
    if (!props.modelValue) {
      mediaStream.getTracks().forEach((track) => track.stop())
      return
    }

    // 等待 video 标签渲染完成后再绑定流
    stream.value = mediaStream
    await nextTick()
    if (!videoRef.value) {
      stopCamera()
      return
    }
    videoRef.value.srcObject = mediaStream
    await videoRef.value.play().catch(() => {})
  } catch (error) {
    stopCamera()
    const name = error?.name
    if (name === 'NotAllowedError') {
      ElMessage.error('摄像头权限被拒绝，请在浏览器地址栏允许访问摄像头')
    } else if (name === 'NotFoundError' || name === 'DevicesNotFoundError') {
      ElMessage.error('未检测到可用摄像头，请检查设备连接')
    } else if (name === 'NotReadableError') {
      ElMessage.error('摄像头被其他程序占用，请关闭后重试')
    } else {
      ElMessage.error('摄像头开启失败，请检查权限或设备')
    }
  } finally {
    opening.value = false
  }
}

/** 关闭摄像头并释放资源 */
function stopCamera() {
  if (videoRef.value) {
    videoRef.value.srcObject = null
  }
  stream.value?.getTracks().forEach((track) => track.stop())
  stream.value = null
}

/** 截取当前画面并上传识别 */
async function captureAndRecognize() {
  const video = videoRef.value
  if (!video || !stream.value) return
  if (!video.videoWidth || !video.videoHeight) {
    ElMessage.warning('画面尚未准备好，请稍等再拍')
    return
  }

  capturing.value = true
  try {
    const canvas = document.createElement('canvas')
    canvas.width = video.videoWidth
    canvas.height = video.videoHeight
    canvas.getContext('2d').drawImage(video, 0, 0, canvas.width, canvas.height)

    const blob = await new Promise((resolve, reject) => {
      canvas.toBlob(
        (result) => (result ? resolve(result) : reject(new Error('截取画面失败'))),
        'image/jpeg',
        0.92
      )
    })

    const file = new File([blob], `medicine-box-${Date.now()}.jpg`, { type: 'image/jpeg' })
    const text = await recognizeMedicineBox(file)
    if (!text) {
      ElMessage.warning('未识别到药品名称，请调整角度后重试')
      return
    }

    emit('recognized', text)
    ElMessage.success('药盒识别成功')
    visible.value = false
  } catch (error) {
    ElMessage.error('药盒识别失败，请重试')
  } finally {
    capturing.value = false
  }
}

// 组件卸载时确保摄像头已关闭，避免摄像头指示灯常亮
onBeforeUnmount(stopCamera)
</script>

<template>
  <el-dialog
    v-model="visible"
    title="拍照识别药盒"
    width="560px"
    :close-on-click-modal="false"
    @closed="stopCamera"
  >
    <div class="camera-box">
      <video v-show="cameraOn" ref="videoRef" class="camera-video" autoplay playsinline muted />
      <div v-if="!cameraOn" class="camera-placeholder">摄像头未开启</div>
    </div>

    <template #footer>
      <template v-if="cameraOn">
        <el-button :disabled="capturing" @click="stopCamera">关闭摄像头</el-button>
        <el-button
          type="primary"
          :loading="capturing"
          :disabled="capturing"
          @click="captureAndRecognize"
        >
          {{ capturing ? '识别中...' : '拍照识别' }}
        </el-button>
      </template>
      <el-button v-else type="primary" :loading="opening" :disabled="opening" @click="openCamera">
        {{ opening ? '正在开启...' : '打开摄像头' }}
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.camera-box {
  position: relative;
  width: 100%;
  aspect-ratio: 4 / 3;
  overflow: hidden;
  background: #000;
  border-radius: 8px;
}

.camera-video {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.camera-placeholder {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 100%;
  color: #a8b0b8;
  font-size: 14px;
}
</style>
