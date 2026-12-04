<script setup>
import { computed, nextTick, ref, watch } from 'vue'
import { Search } from '@element-plus/icons-vue'

/**
 * Ctrl+K 命令面板
 *
 * 页面有 25 个入口，靠分组抽屉已经少点一次，但「知道名字想直达」仍然要翻。
 * 这里把页面清单与当前绑定老人放在同一个搜索框里：
 *   - 页面：按名称 / 分组 / 路径模糊匹配，回车直达；
 *   - 老人：按姓名 / 手机号匹配，回车跳转到他的用药记录。
 * 纯本地过滤，不发请求，打开即用。
 */
const props = defineProps({
  modelValue: { type: Boolean, default: false },
  pages: { type: Array, default: () => [] },
  elders: { type: Array, default: () => [] }
})

const emit = defineEmits(['update:modelValue', 'select'])

const keyword = ref('')
const activeIndex = ref(0)
const inputRef = ref(null)

const results = computed(() => {
  const query = keyword.value.trim().toLowerCase()
  const matches = (value) => String(value || '').toLowerCase().includes(query)

  const pages = props.pages
    .filter((page) => !query || matches(page.label) || matches(page.group) || matches(page.path))
    .map((page) => ({ ...page, type: 'page' }))

  const elders = props.elders
    .filter((elder) => !query || matches(elder.name) || String(elder.phone || '').includes(query))
    .map((elder) => ({
      type: 'elder',
      id: elder.id,
      name: elder.name,
      label: elder.name || '未命名老人'
    }))

  return [...pages, ...elders]
})

watch(
  () => props.modelValue,
  (open) => {
    if (!open) return
    keyword.value = ''
    activeIndex.value = 0
    nextTick(() => inputRef.value?.focus())
  }
)

watch(keyword, () => {
  activeIndex.value = 0
})

function close() {
  emit('update:modelValue', false)
}

function choose(item) {
  if (!item) return
  emit('select', item)
  close()
}

function onKeydown(event) {
  if (event.key === 'Escape') {
    close()
    return
  }
  const total = results.value.length
  if (!total) return
  if (event.key === 'ArrowDown') {
    event.preventDefault()
    activeIndex.value = (activeIndex.value + 1) % total
  } else if (event.key === 'ArrowUp') {
    event.preventDefault()
    activeIndex.value = (activeIndex.value - 1 + total) % total
  } else if (event.key === 'Enter') {
    event.preventDefault()
    choose(results.value[activeIndex.value])
  }
}
</script>

<template>
  <Teleport to="body">
    <transition name="palette">
      <div v-if="modelValue" class="palette-mask" @click.self="close">
        <div class="palette" role="dialog" aria-modal="true" aria-label="页面与老人搜索">
          <div class="palette-search">
            <el-icon class="palette-search-icon"><Search /></el-icon>
            <input
              ref="inputRef"
              v-model="keyword"
              type="text"
              placeholder="搜索页面或老人姓名…"
              aria-label="搜索页面或老人姓名"
              @keydown="onKeydown"
            />
            <kbd>Esc</kbd>
          </div>

          <ul v-if="results.length" class="palette-list" role="listbox">
            <li v-for="(item, index) in results" :key="`${item.type}-${item.path || item.id}`">
              <button
                type="button"
                class="palette-item"
                :class="{ active: index === activeIndex }"
                @mouseenter="activeIndex = index"
                @click="choose(item)"
              >
                <span class="item-main">
                  <span class="item-label">{{ item.label }}</span>
                  <span class="item-desc">{{ item.type === 'elder' ? '查看用药记录' : item.group }}</span>
                </span>
                <span class="item-type" :class="{ elder: item.type === 'elder' }">
                  {{ item.type === 'elder' ? '老人' : '页面' }}
                </span>
              </button>
            </li>
          </ul>
          <p v-else class="palette-empty">没有匹配的页面或老人</p>

          <div class="palette-foot">
            <span><kbd>↑</kbd><kbd>↓</kbd> 选择</span>
            <span><kbd>Enter</kbd> 打开</span>
            <span>Ctrl + K 随时唤起</span>
          </div>
        </div>
      </div>
    </transition>
  </Teleport>
</template>

<style scoped>
.palette-mask {
  position: fixed;
  inset: 0;
  z-index: 4000;
  display: flex;
  justify-content: center;
  align-items: flex-start;
  padding: 12vh 16px 24px;
  background: rgba(6, 32, 27, 0.36);
  backdrop-filter: blur(6px);
}

.palette {
  width: min(560px, 100%);
  max-height: 68vh;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border-strong, rgba(16, 39, 36, 0.16));
  border-radius: 22px;
  box-shadow: var(--app-shadow-lg, 0 30px 72px -34px rgba(10, 47, 43, 0.48));
}

.palette-search {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 16px 18px;
  border-bottom: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
}

.palette-search-icon {
  font-size: 16px;
  color: var(--app-primary, #0f766e);
}

.palette-search input {
  flex: 1;
  min-width: 0;
  font-family: inherit;
  font-size: 15px;
  color: var(--app-text, #102724);
  background: transparent;
  border: none;
  outline: none;
}

.palette-search input::placeholder {
  color: #a9b4ae;
}

kbd {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 20px;
  height: 21px;
  padding: 0 6px;
  font-family: inherit;
  font-size: 10.5px;
  color: var(--app-text-sub, #4d605b);
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: 6px;
}

.palette-list {
  flex: 1;
  margin: 0;
  padding: 6px;
  overflow-y: auto;
  list-style: none;
}

.palette-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
  padding: 10px 12px;
  text-align: left;
  background: transparent;
  border: none;
  border-radius: 12px;
  cursor: pointer;
  transition: background-color var(--app-transition, 0.24s ease);
}

.palette-item:hover {
  background: rgba(16, 39, 36, 0.04);
}

.palette-item.active {
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
  box-shadow: inset 0 0 0 1px var(--page-accent-border, rgba(15, 118, 110, 0.28));
}

.item-main {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.item-label {
  font-size: 13.5px;
  font-weight: 650;
  color: var(--app-text, #102724);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.item-desc {
  font-size: 11.5px;
  color: var(--app-text-muted, #8a9a94);
}

.item-type {
  flex: none;
  padding: 3px 9px;
  font-size: 10.5px;
  color: var(--app-text-sub, #4d605b);
  background: rgba(16, 39, 36, 0.05);
  border-radius: 999px;
}

.item-type.elder {
  color: var(--app-primary, #0f766e);
  background: var(--app-primary-soft, #e9f4f1);
}

.palette-empty {
  margin: 0;
  padding: 28px 16px;
  font-size: 12.5px;
  color: var(--app-text-muted, #8a9a94);
  text-align: center;
}

.palette-foot {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 10px 18px;
  font-size: 11px;
  color: var(--app-text-muted, #8a9a94);
  background: rgba(250, 247, 239, 0.8);
  border-top: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
}

.palette-foot span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.palette-enter-active,
.palette-leave-active {
  transition: opacity 0.18s ease;
}

.palette-enter-active .palette,
.palette-leave-active .palette {
  transition: transform 0.22s cubic-bezier(0.16, 1, 0.3, 1);
}

.palette-enter-from,
.palette-leave-to {
  opacity: 0;
}

.palette-enter-from .palette,
.palette-leave-to .palette {
  transform: translateY(-8px) scale(0.98);
}

@media (max-width: 640px) {
  .palette-mask {
    padding-top: 8vh;
  }

  .palette {
    max-height: 76vh;
  }
}
</style>
