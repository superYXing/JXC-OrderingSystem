<template>
  <div class="detail-editor">
    <div v-for="(block, index) in blocks" :key="block.id" class="detail-block">
      <el-input
        v-if="block.type === 'text'"
        v-model="block.value"
        type="textarea"
        :autosize="{ minRows: 2 }"
        aria-label="详情文字"
        placeholder="输入食材、口味或保存方式"
        @input="publish"
      />
      <img v-else :src="block.value" alt="商品详情图片" />
      <div class="detail-actions">
        <el-button text size="small" :disabled="index === 0" @click="move(index, -1)">上移</el-button>
        <el-button text size="small" :disabled="index === blocks.length - 1" @click="move(index, 1)">下移</el-button>
        <el-button text size="small" @click="remove(index)">删除</el-button>
      </div>
    </div>
    <div class="detail-actions">
      <el-button @click="addText">添加文字</el-button>
      <el-upload :http-request="uploadImage" :show-file-list="false" :disabled="uploading" accept="image/*">
        <el-button :loading="uploading">上传图片</el-button>
      </el-upload>
    </div>
    <p v-if="modelValue.length > 4000" class="detail-warning">商品详情过长，请减少文字或图片。</p>
  </div>
</template>

<script setup>
import { nextTick, onBeforeUnmount, ref } from 'vue'
import { ElMessage } from 'element-plus'
import request from '@/utils/request'

const props = defineProps({ modelValue: { type: String, default: '' } })
const emit = defineEmits(['update:modelValue', 'update:uploading'])
let nextId = 0
const blocks = ref(readBlocks(props.modelValue))
const uploading = ref(false)
let mounted = true

function imageUrl(value) {
  const url = value?.trim()
  return /^(https?:\/\/|\/\/|\/(?!\/))/i.test(url || '') ? url : ''
}

function readBlocks(html) {
  const template = document.createElement('template')
  template.innerHTML = html
  const result = []
  let pending = ''
  function flush() {
    if (pending.trim()) result.push({ id: nextId++, type: 'text', value: pending.trim() })
    pending = ''
  }
  function visit(node) {
    if (node.nodeType === Node.TEXT_NODE) {
      pending += node.nodeValue
      return
    }
    const tag = node.nodeName
    if (['SCRIPT', 'STYLE', 'TEMPLATE', 'IFRAME', 'OBJECT'].includes(tag)) return
    if (tag === 'IMG') {
      flush()
      const url = imageUrl(node.getAttribute('src'))
      if (url) result.push({ id: nextId++, type: 'image', value: url })
      return
    }
    if (tag === 'BR') pending += '\n'
    const paragraph = /^(P|DIV|LI|H[1-6]|BLOCKQUOTE|SECTION|TR)$/.test(tag)
    if (paragraph) flush()
    node.childNodes.forEach(visit)
    if (paragraph) flush()
  }
  visit(template.content)
  flush()
  return result
}

function escapeHtml(value) {
  return value.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;').replaceAll('"', '&quot;')
}

function publish() {
  const html = blocks.value.map(({ type, value }) => {
    if (type === 'image') return `<p><img src="${escapeHtml(value)}" style="width:100%;height:auto" /></p>`
    return value.trim() ? `<p>${escapeHtml(value).replaceAll('\n', '<br />')}</p>` : ''
  }).join('')
  emit('update:modelValue', html)
}

async function addText(event) {
  const button = event.currentTarget
  blocks.value.push({ id: nextId++, type: 'text', value: '' })
  await nextTick()
  const fields = button?.closest('.detail-editor')?.querySelectorAll('textarea')
  fields?.[fields.length - 1]?.focus()
}

function move(index, offset) {
  const [block] = blocks.value.splice(index, 1)
  blocks.value.splice(index + offset, 0, block)
  publish()
}

function remove(index) {
  blocks.value.splice(index, 1)
  publish()
}

async function uploadImage({ file }) {
  if (uploading.value) return
  uploading.value = true
  emit('update:uploading', true)
  const data = new FormData()
  data.append('file', file)
  try {
    const response = await request({ url: '/storage/create', method: 'post', data, headers: { 'Content-Type': 'multipart/form-data' } })
    const url = imageUrl(response.url)
    if (!url) throw new Error('上传服务未返回可用的图片地址')
    if (!mounted) return
    blocks.value.push({ id: nextId++, type: 'image', value: url })
    publish()
  } catch (error) {
    if (mounted) ElMessage.error(error.message || '图片上传失败')
  } finally {
    if (mounted) {
      uploading.value = false
      emit('update:uploading', false)
    }
  }
}

onBeforeUnmount(() => {
  mounted = false
  if (uploading.value) emit('update:uploading', false)
})
</script>

<style scoped>
.detail-editor {
  width: 100%;
  padding: 12px;
  border: 1px solid var(--el-border-color);
  border-radius: 10px;
}
.detail-block {
  margin-bottom: 12px;
  padding-bottom: 6px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}
.detail-block img {
  display: block;
  max-width: 100%;
  max-height: 280px;
  object-fit: contain;
  border-radius: 6px;
}
.detail-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}
.detail-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
.detail-warning {
  margin: 6px 0 0;
  color: var(--el-color-danger);
}
</style>
