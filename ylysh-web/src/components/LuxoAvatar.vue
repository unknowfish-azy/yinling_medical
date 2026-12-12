<script setup>
/**
 * LuxoAvatar：伪 3D 数字伙伴形象（SVG + CSS）
 *
 * 按参考图（LUXO 数字人）一比一还原：短黑发中分、细长脸、深色立领、
 * 右手抬手示意的半写实风格。没有 GLB 资产，就用分层渐变、边缘光、
 * 高光与软阴影在代码里堆出体积感，不依赖 WebGL。
 *
 * 表情沿用图一的 8 种形态，由 expression 驱动；speaking 为真时嘴部开合；
 * status 只影响轻微姿态与节奏，不改变形象本身。
 */
import { computed } from 'vue'

const props = defineProps({
  // 表情：resting/neutral/smile/smileTeeth/happy/wink/blink/surprise/sadness/concerned/frown/alert
  expression: { type: String, default: 'resting' },
  // 业务状态：idle/listening/thinking/speaking/comfort
  status: { type: String, default: 'idle' },
  // 是否正在播报
  speaking: { type: Boolean, default: false },
  // 形象尺寸（px）；传 0 表示由外部 CSS 决定，便于各页面按断点缩放
  size: { type: Number, default: 0 },
  label: { type: String, default: '灵犀守护照护助手' }
})

const FACE = {
  resting: { eyes: 'open', brows: 'soft', mouth: 'soft' },
  neutral: { eyes: 'open', brows: 'soft', mouth: 'soft' },
  smile: { eyes: 'open', brows: 'soft', mouth: 'smile' },
  smileTeeth: { eyes: 'open', brows: 'soft', mouth: 'teeth' },
  happy: { eyes: 'open', brows: 'raised', mouth: 'grin' },
  wink: { eyes: 'wink', brows: 'soft', mouth: 'smile' },
  blink: { eyes: 'closed', brows: 'soft', mouth: 'soft' },
  surprise: { eyes: 'wide', brows: 'raised', mouth: 'o' },
  alert: { eyes: 'wide', brows: 'raised', mouth: 'o' },
  sadness: { eyes: 'open', brows: 'sad', mouth: 'frownSoft' },
  concerned: { eyes: 'open', brows: 'furrow', mouth: 'flat' },
  frown: { eyes: 'open', brows: 'furrow', mouth: 'frown' }
}

const face = computed(() => FACE[props.expression] || FACE.resting)

const eyesOpen = computed(() => face.value.eyes === 'open' || face.value.eyes === 'wide')

const BROW = {
  soft: { l: 'M92,85 Q98,80 106,84', r: 'M134,84 Q142,80 148,85' },
  raised: { l: 'M92,80 Q98,75 106,79', r: 'M134,79 Q142,75 148,80' },
  furrow: { l: 'M92,83 Q98,85 106,89', r: 'M134,89 Q142,85 148,83' },
  sad: { l: 'M92,89 Q98,84 106,83', r: 'M134,83 Q142,84 148,89' }
}
const brow = computed(() => BROW[face.value.brows] || BROW.soft)

const MOUTH = {
  soft: 'M110,141 Q120,146 130,141',
  frownSoft: 'M112,145 Q120,141 128,145',
  flat: 'M113,143 L127,143',
  frown: 'M110,147 Q120,139 130,147'
}
const mouthPath = computed(() => MOUTH[face.value.mouth] ?? MOUTH.soft)
const mouthIsO = computed(() => face.value.mouth === 'o')
</script>

<template>
  <div
    class="luxo"
    :class="[`is-${status}`, { 'is-speaking': speaking }]"
    :style="size > 0 ? { width: size + 'px', height: size + 'px' } : {}"
  >
    <svg class="luxo-svg" viewBox="0 0 240 300" role="img" :aria-label="label" xmlns="http://www.w3.org/2000/svg">
      <defs>
        <!-- 皮肤：主光在左上，右下压暖影，左缘再补一层冷光 -->
        <linearGradient id="lxSkin" x1="0.16" y1="0" x2="0.84" y2="1">
          <stop offset="0" stop-color="#fff4e8" />
          <stop offset="0.42" stop-color="#f8ddc6" />
          <stop offset="1" stop-color="#e3b699" />
        </linearGradient>
        <linearGradient id="lxSkinArm" x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" stop-color="#ffead6" />
          <stop offset="1" stop-color="#e6b797" />
        </linearGradient>
        <radialGradient id="lxCheek" cx="0.5" cy="0.5" r="0.5">
          <stop offset="0" stop-color="#f79aa0" stop-opacity="0.4" />
          <stop offset="1" stop-color="#f79aa0" stop-opacity="0" />
        </radialGradient>
        <linearGradient id="lxCoolRim" x1="0" y1="0" x2="1" y2="0">
          <stop offset="0" stop-color="#9fd0ff" stop-opacity="0.5" />
          <stop offset="0.45" stop-color="#9fd0ff" stop-opacity="0" />
        </linearGradient>
        <!-- 头发：近黑的冷调，顶部一层蓝光 -->
        <linearGradient id="lxHairBack" x1="0.22" y1="0" x2="0.78" y2="1">
          <stop offset="0" stop-color="#2b3358" />
          <stop offset="0.45" stop-color="#151a33" />
          <stop offset="1" stop-color="#06080f" />
        </linearGradient>
        <linearGradient id="lxHairFront" x1="0.12" y1="0" x2="0.88" y2="1">
          <stop offset="0" stop-color="#39436b" />
          <stop offset="0.5" stop-color="#171d3a" />
          <stop offset="1" stop-color="#080b18" />
        </linearGradient>
        <linearGradient id="lxHairSheen" x1="0" y1="0" x2="1" y2="0">
          <stop offset="0" stop-color="#ffffff" stop-opacity="0" />
          <stop offset="0.45" stop-color="#bcd8ff" stop-opacity="0.3" />
          <stop offset="1" stop-color="#ffffff" stop-opacity="0" />
        </linearGradient>
        <!-- 服装：深藏蓝，肩线更亮 -->
        <linearGradient id="lxCloth" x1="0.15" y1="0" x2="0.9" y2="1">
          <stop offset="0" stop-color="#2f3d66" />
          <stop offset="0.4" stop-color="#1a2342" />
          <stop offset="1" stop-color="#070b18" />
        </linearGradient>
        <linearGradient id="lxCollar" x1="0" y1="0" x2="0.8" y2="1">
          <stop offset="0" stop-color="#4a5987" />
          <stop offset="0.55" stop-color="#242e51" />
          <stop offset="1" stop-color="#10162e" />
        </linearGradient>
        <linearGradient id="lxLip" x1="0" y1="0" x2="0" y2="1">
          <stop offset="0" stop-color="#c07a84" />
          <stop offset="1" stop-color="#9c5261" />
        </linearGradient>
        <radialGradient id="lxIris" cx="0.34" cy="0.3" r="0.75">
          <stop offset="0" stop-color="#8a6248" />
          <stop offset="0.5" stop-color="#4a2f22" />
          <stop offset="1" stop-color="#1b100c" />
        </radialGradient>
        <radialGradient id="lxGround" cx="0.5" cy="0.5" r="0.5">
          <stop offset="0" stop-color="#000000" stop-opacity="0.3" />
          <stop offset="1" stop-color="#000000" stop-opacity="0" />
        </radialGradient>
        <filter id="lxBlur" x="-40%" y="-40%" width="180%" height="180%">
          <feGaussianBlur stdDeviation="4" />
        </filter>
        <filter id="lxBlurSoft" x="-40%" y="-40%" width="180%" height="180%">
          <feGaussianBlur stdDeviation="9" />
        </filter>
        <!-- 眼睛用同一副杏形轮廓做裁剪，保证瞳孔不会溢出眼白 -->
        <clipPath id="lxEyeL">
          <path d="M90.5,109 C93,101 101,97 108.5,100.5 C113.5,103 115,108 113.5,112 C111,116.5 102.5,118 96.5,115 C92.5,113 90.5,111 90.5,109 Z" />
        </clipPath>
        <clipPath id="lxEyeR">
          <path d="M149.5,109 C147,101 139,97 131.5,100.5 C126.5,103 125,108 126.5,112 C129,116.5 137.5,118 143.5,115 C147.5,113 149.5,111 149.5,109 Z" />
        </clipPath>
      </defs>

      <!-- 地面投影 -->
      <ellipse cx="120" cy="288" rx="84" ry="12" fill="url(#lxGround)" />

      <!-- 抬起的右手：袖在身后，手掌压在身体之上 -->
      <g class="luxo-arm">
        <path d="M172,248 C196,254 210,240 207,214" stroke="url(#lxCloth)" stroke-width="27" stroke-linecap="round" fill="none" />
        <path d="M184,253 C200,254 208,244 205,226" stroke="#9fd0ff" stroke-opacity="0.14" stroke-width="4" stroke-linecap="round" fill="none" />
        <path d="M168,246 C190,251 203,238 201,216" stroke="#ffffff" stroke-opacity="0.1" stroke-width="6" stroke-linecap="round" fill="none" />
        <ellipse cx="207" cy="208" rx="15" ry="10" fill="url(#lxCollar)" transform="rotate(16 207 208)" />
        <ellipse cx="207" cy="208" rx="15" ry="10" fill="none" stroke="#ffffff" stroke-opacity="0.22" stroke-width="1.2" transform="rotate(16 207 208)" />
      </g>

      <!-- 身体：立领长衫，肩线加亮 -->
      <g class="luxo-body">
        <path d="M36,300 C39,250 64,216 98,204 L142,204 C176,216 201,250 204,300 Z" fill="url(#lxCloth)" stroke="#7fa6d8" stroke-opacity="0.2" stroke-width="1.3" />
        <path d="M84,210 C78,236 74,264 73,296" stroke="#000000" stroke-opacity="0.18" stroke-width="2" fill="none" stroke-linecap="round" />
        <path d="M156,210 C162,236 166,264 167,296" stroke="#000000" stroke-opacity="0.14" stroke-width="2" fill="none" stroke-linecap="round" />
        <path d="M120,208 L120,296" stroke="#000000" stroke-opacity="0.22" stroke-width="1.6" />
        <path d="M120,208 L120,296" stroke="#8ea2d8" stroke-opacity="0.12" stroke-width="1" transform="translate(1.5 0)" />
        <path d="M54,262 C64,230 80,212 96,206" stroke="#8ea2d8" stroke-opacity="0.24" stroke-width="3" stroke-linecap="round" fill="none" />
        <path d="M186,262 C176,230 160,212 144,206" stroke="#9fd0ff" stroke-opacity="0.16" stroke-width="3" stroke-linecap="round" fill="none" />
      </g>

      <!-- 脖子与立领 -->
      <g class="luxo-neck">
        <path d="M107,150 L133,150 L133,192 Q120,198 107,192 Z" fill="#eec4a8" />
        <path d="M107,152 Q120,166 133,152 L133,162 Q120,174 107,162 Z" fill="#c08a68" opacity="0.5" />
      </g>
      <g class="luxo-collar">
        <path d="M99,180 C101,168 139,168 141,180 L143,200 C134,206 106,206 97,200 Z" fill="url(#lxCollar)" />
        <path d="M99,180 C101,168 139,168 141,180" stroke="#ffffff" stroke-opacity="0.34" stroke-width="1.5" fill="none" />
        <path d="M97,200 C106,206 134,206 143,200" stroke="#000000" stroke-opacity="0.3" stroke-width="1.6" fill="none" />
        <circle cx="145" cy="228" r="8.5" fill="none" stroke="#a9b8da" stroke-opacity="0.55" stroke-width="1.6" />
        <path d="M140,233 L150,223" stroke="#a9b8da" stroke-opacity="0.45" stroke-width="1.4" stroke-linecap="round" />
      </g>

      <!-- 后发：包住头型，发尾在颌线外翻 -->
      <g class="luxo-hair-back">
        <path
          d="M58,118 C54,56 86,22 120,22 C154,22 186,56 182,118 C182,142 174,158 162,169 C156,158 152,146 150,132 L90,132 C88,146 84,158 78,169 C66,158 58,142 58,118 Z"
          fill="url(#lxHairBack)"
        />
        <path d="M66,150 C62,132 62,110 66,94 L78,98 C74,118 74,142 78,158 Z" fill="#000000" opacity="0.2" />
        <path d="M174,146 C178,128 178,108 174,92 L162,96 C166,116 166,140 162,156 Z" fill="#7f8bbd" opacity="0.12" />
      </g>

      <!-- 脸：细长鹅蛋形，尖下巴 -->
      <path
        class="luxo-face"
        d="M120,40 C150,40 172,63 172,98 C172,125 160,148 140,160 C133,164 126,166 120,166 C114,166 107,164 100,160 C80,148 68,125 68,98 C68,63 90,40 120,40 Z"
        fill="url(#lxSkin)"
      />
      <!-- 下颌与侧脸阴影 -->
      <path d="M154,84 C158,104 154,126 142,140 C151,132 162,114 164,92 Z" fill="#cf9473" opacity="0.3" />
      <ellipse cx="87" cy="121" rx="9" ry="13" fill="#cf9473" opacity="0.14" />
      <path d="M120,40 C150,40 172,63 172,98 C172,125 160,148 140,160" fill="none" stroke="url(#lxCoolRim)" stroke-width="3" opacity="0.35" />
      <ellipse cx="92" cy="126" rx="14" ry="8" fill="url(#lxCheek)" />
      <ellipse cx="148" cy="126" rx="14" ry="8" fill="url(#lxCheek)" />

      <!-- 眉毛 -->
      <path :d="brow.l" stroke="#2c2533" stroke-width="1.9" stroke-linecap="round" fill="none" />
      <path :d="brow.r" stroke="#2c2533" stroke-width="1.9" stroke-linecap="round" fill="none" />

      <!-- 眼睛 -->
      <g v-if="eyesOpen" class="luxo-eyes">
        <g>
          <path
            d="M90.5,109 C93,101 101,97 108.5,100.5 C113.5,103 115,108 113.5,112 C111,116.5 102.5,118 96.5,115 C92.5,113 90.5,111 90.5,109 Z"
            fill="#f7e8db"
          />
          <g clip-path="url(#lxEyeL)">
            <ellipse cx="102" cy="109" rx="7.4" ry="8.6" fill="url(#lxIris)" />
            <ellipse cx="102" cy="109.4" rx="3.4" ry="4" fill="#120b08" />
            <circle cx="99.4" cy="105.6" r="1.9" fill="#ffffff" opacity="0.95" />
            <circle cx="105" cy="112.4" r="1" fill="#ffffff" opacity="0.6" />
          </g>
          <path
            d="M91,107.6 C94,100.6 102,97 109,100.4"
            stroke="#a9715a"
            stroke-width="1.4"
            stroke-linecap="round"
            fill="none"
            opacity="0.62"
          />
          <path d="M94,115.4 Q99,117 104,115.4" stroke="#c98c7f" stroke-width="0.9" stroke-linecap="round" fill="none" opacity="0.35" />
        </g>
        <g>
          <path
            d="M149.5,109 C147,101 139,97 131.5,100.5 C126.5,103 125,108 126.5,112 C129,116.5 137.5,118 143.5,115 C147.5,113 149.5,111 149.5,109 Z"
            fill="#f7e8db"
          />
          <g clip-path="url(#lxEyeR)">
            <ellipse cx="138" cy="109" rx="7.4" ry="8.6" fill="url(#lxIris)" />
            <ellipse cx="138" cy="109.4" rx="3.4" ry="4" fill="#120b08" />
            <circle cx="135.4" cy="105.6" r="1.9" fill="#ffffff" opacity="0.95" />
            <circle cx="141" cy="112.4" r="1" fill="#ffffff" opacity="0.6" />
          </g>
          <path
            d="M149,107.6 C146,100.6 138,97 131,100.4"
            stroke="#a9715a"
            stroke-width="1.4"
            stroke-linecap="round"
            fill="none"
            opacity="0.62"
          />
          <path d="M136,115.4 Q141,117 146,115.4" stroke="#c98c7f" stroke-width="0.9" stroke-linecap="round" fill="none" opacity="0.35" />
        </g>
      </g>
      <g v-else-if="face.eyes === 'wink'">
        <path d="M91,110 Q101,116 111,110" stroke="#1e1a26" stroke-width="1.7" stroke-linecap="round" fill="none" />
        <g>
          <path
            d="M149.5,109 C147,101 139,97 131.5,100.5 C126.5,103 125,108 126.5,112 C129,116.5 137.5,118 143.5,115 C147.5,113 149.5,111 149.5,109 Z"
            fill="#f7e8db"
          />
          <g clip-path="url(#lxEyeR)">
            <ellipse cx="138" cy="109" rx="7.4" ry="8.6" fill="url(#lxIris)" />
            <ellipse cx="138" cy="109.4" rx="3.4" ry="4" fill="#120b08" />
            <circle cx="135.4" cy="105.6" r="1.9" fill="#ffffff" opacity="0.95" />
          </g>
          <path
            d="M149,107.6 C146,100.6 138,97 131,100.4"
            stroke="#a9715a"
            stroke-width="1.4"
            stroke-linecap="round"
            fill="none"
            opacity="0.62"
          />
        </g>
      </g>
      <g v-else>
        <path d="M91,110 Q101,116 111,110" stroke="#1e1a26" stroke-width="1.7" stroke-linecap="round" fill="none" />
        <path d="M129,110 Q138,116 147,110" stroke="#1e1a26" stroke-width="1.7" stroke-linecap="round" fill="none" />
      </g>

      <!-- 鼻子：只留阴影与一点高光 -->
      <path d="M118,114 C116.4,121 115.6,125 118.4,127" stroke="#d59a74" stroke-width="1.7" stroke-linecap="round" fill="none" opacity="0.85" />
      <path d="M115,112 C113.4,119 113.6,124 115.4,127" stroke="#c98d6b" stroke-width="2.2" stroke-linecap="round" fill="none" opacity="0.22" />
      <path d="M114,127 Q116,129 118,128" stroke="#c98d6b" stroke-width="1.2" stroke-linecap="round" fill="none" opacity="0.6" />
      <ellipse cx="117" cy="119" rx="1.8" ry="3.2" fill="#ffffff" opacity="0.22" />

      <!-- 嘴：播报时开合，其余按表情 -->
      <g class="luxo-mouth">
        <template v-if="speaking">
          <ellipse class="luxo-speech-mouth" cx="120" cy="142" rx="8" ry="5.4" fill="#7d3644" />
          <ellipse cx="120" cy="144.6" rx="4.6" ry="2.2" fill="#c07284" opacity="0.65" />
        </template>
        <template v-else-if="mouthIsO">
          <ellipse cx="120" cy="142" rx="5.6" ry="7" fill="#7d3644" />
          <ellipse cx="120" cy="144" rx="3.4" ry="3.2" fill="#b86677" opacity="0.65" />
        </template>
        <template v-else-if="face.mouth === 'smile' || face.mouth === 'teeth' || face.mouth === 'grin'">
          <path
            :d="face.mouth === 'grin'
              ? 'M105,138 Q120,156 135,138 Q120,146 105,138 Z'
              : 'M108,139 Q120,150 132,139 Q120,145 108,139 Z'"
            fill="url(#lxLip)"
          />
          <path
            :d="face.mouth === 'grin'
              ? 'M107,139 Q120,147 133,139 Q120,143 107,139 Z'
              : 'M109,139.6 Q120,146 131,139.6 Q120,142.6 109,139.6 Z'"
            :fill="face.mouth === 'teeth' ? '#fffaf7' : '#5d2531'"
            opacity="0.95"
          />
          <path
            :d="face.mouth === 'grin' ? 'M105,138 Q120,156 135,138' : 'M108,139 Q120,150 132,139'"
            stroke="#8e4453"
            stroke-width="1.5"
            stroke-linecap="round"
            fill="none"
          />
          <ellipse cx="120" cy="149" rx="7" ry="2" fill="#ffb0b8" opacity="0.18" />
        </template>
        <template v-else>
          <path :d="mouthPath" stroke="#a35664" stroke-width="2.8" stroke-linecap="round" fill="none" />
          <ellipse
            v-if="face.mouth === 'soft'"
            cx="120"
            cy="143.4"
            rx="6"
            ry="2.2"
            fill="#d18d97"
            opacity="0.3"
          />
        </template>
      </g>

      <!-- 前发：中分刘海 + 两侧发丝 -->
      <g class="luxo-hair-front">
        <path
          d="M70,102 C68,58 90,34 120,34 L120,48 C109,52 100,62 95,74 C91,84 90,96 91,106 C84,105 77,104 70,102 Z"
          fill="url(#lxHairFront)"
        />
        <path
          d="M170,102 C172,58 150,34 120,34 L120,48 C131,52 140,62 145,74 C149,84 150,96 149,106 C156,105 163,104 170,102 Z"
          fill="url(#lxHairFront)"
        />
        <path d="M70,102 C68,126 70,148 77,166 C83,152 83,130 84,110 Z" fill="url(#lxHairFront)" />
        <path d="M169,100 C171,124 169,146 162,164 C156,150 156,128 155,108 Z" fill="url(#lxHairFront)" />
        <!-- 发丝高光：几道细弧让黑发有光泽，不糊成一块 -->
        <path d="M82,66 C92,52 106,46 118,45" stroke="url(#lxHairSheen)" stroke-width="3" stroke-linecap="round" fill="none" />
        <path d="M124,45 C136,45 148,50 156,58" stroke="#ffffff" stroke-opacity="0.1" stroke-width="2.4" stroke-linecap="round" fill="none" />
        <path d="M78,92 C77,112 78,134 82,150" stroke="#8f9dd0" stroke-opacity="0.26" stroke-width="1.8" stroke-linecap="round" fill="none" />
        <path d="M162,92 C163,112 162,134 158,150" stroke="#8f9dd0" stroke-opacity="0.18" stroke-width="1.8" stroke-linecap="round" fill="none" />
      </g>

      <!-- 边缘光：左上冷光，把人从深色背景里拉出来 -->
      <path
        d="M72,80 C76,50 96,34 118,31"
        stroke="#bfe6ff"
        stroke-opacity="0.4"
        stroke-width="2"
        stroke-linecap="round"
        fill="none"
      />
      <path
        d="M52,268 C58,242 70,222 86,210"
        stroke="#9be9ff"
        stroke-opacity="0.2"
        stroke-width="2.4"
        stroke-linecap="round"
        fill="none"
      />

      <!-- 手掌：掌心朝前，四指并拢上举 -->
      <g class="luxo-hand">
        <path d="M199,201 L211,205 L208,214 L196,210 Z" fill="url(#lxSkinArm)" />
        <ellipse cx="206" cy="190" rx="13" ry="15" fill="url(#lxSkinArm)" transform="rotate(14 206 190)" />
        <path d="M197,180 L192,164" stroke="#f7cba8" stroke-width="6.4" stroke-linecap="round" />
        <path d="M204,176 L203,159" stroke="#fbdcbf" stroke-width="6.8" stroke-linecap="round" />
        <path d="M211,177 L214,161" stroke="#f4c29d" stroke-width="6.2" stroke-linecap="round" />
        <path d="M217,182 L223,169" stroke="#efb990" stroke-width="5.6" stroke-linecap="round" />
        <path d="M195,194 Q188,190 186,181" stroke="#f7cba8" stroke-width="6.2" stroke-linecap="round" fill="none" />
        <path d="M199,186 Q205,192 213,186" stroke="#d99e74" stroke-width="1.3" fill="none" opacity="0.5" />
        <ellipse cx="203" cy="194" rx="4" ry="2.4" fill="#ffd9bd" opacity="0.3" />
      </g>
    </svg>
  </div>
</template>

<style scoped>
.luxo {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 100%;
  max-width: 100%;
  max-height: 100%;
  animation: luxo-float 6s ease-in-out infinite;
}

.luxo-svg {
  width: 100%;
  height: 100%;
  display: block;
  overflow: visible;
  transition: transform 0.5s ease;
}

/* 聆听时上身微微前倾：比单纯换色更像在「听」 */
.luxo.is-listening .luxo-svg {
  transform: rotate(-1.4deg) translateY(2px);
}

.luxo.is-thinking .luxo-svg {
  animation: luxo-think 3.4s ease-in-out infinite;
}

/* 常态眨眼：每 5.6 秒闭合一次 */
.luxo-eyes {
  transform-box: fill-box;
  transform-origin: center;
  animation: luxo-blink 5.6s ease-in-out infinite;
}

.luxo-speech-mouth {
  transform-box: fill-box;
  transform-origin: center;
  animation: luxo-speak 0.36s ease-in-out infinite;
}

@keyframes luxo-float {
  0%,
  100% {
    transform: translateY(0);
  }
  50% {
    transform: translateY(-8px);
  }
}

@keyframes luxo-blink {
  0%,
  92%,
  100% {
    transform: scaleY(1);
  }
  95% {
    transform: scaleY(0.08);
  }
}

@keyframes luxo-speak {
  0%,
  100% {
    transform: scaleY(0.45);
  }
  50% {
    transform: scaleY(1.3);
  }
}

@keyframes luxo-think {
  0%,
  100% {
    transform: rotate(0deg);
  }
  50% {
    transform: rotate(2deg);
  }
}

@media (prefers-reduced-motion: reduce) {
  .luxo,
  .luxo-eyes,
  .luxo-speech-mouth,
  .luxo.is-thinking .luxo-svg,
  .luxo.is-listening .luxo-svg {
    animation: none;
  }

  .luxo-svg {
    transform: none;
  }
}
</style>