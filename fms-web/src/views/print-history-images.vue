<template>
  <section v-if="hasImages" aria-label="版本图片">
    <h5>版本图片</h5>
    <p v-if="loading" role="status">正在读取该版本的图片</p>
    <el-alert v-if="failed" title="无法核验该版本的图片" type="error" :closable="false" show-icon />
    <div v-if="images.length" class="history-images">
      <img v-for="(image, index) in images" :key="image.resourceId" :src="image.url"
        :alt="'该版本图片 ' + (index + 1)" />
    </div>
  </section>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { isPrintImageReference, loadPrintDesignImage, type PrintDesignImage } from '../utils/print-design-images'
import { tenantQueryContext } from '../utils/tenant-query-context'

const props = defineProps<{ tenantCode: string; templateId: string; versionId: string; layoutJson: string }>()
const request = new AbortController()
const images = shallowRef<PrintDesignImage[]>([])
const hasImages = ref(false)
const loading = ref(false)
const failed = ref(false)

function clearImages() {
  request.abort()
  images.value.forEach(image => URL.revokeObjectURL(image.url))
  images.value = []
}

watch(() => tenantQueryContext.generation, clearImages, { flush: 'sync' })
onUnmounted(clearImages)

onMounted(async () => {
  const resolved = new Map<string, PrintDesignImage>()
  try {
    const layout = JSON.parse(props.layoutJson) as { nodes?: { type?: string; resourceId?: string; resourceSha256?: string }[] }
    if (!Array.isArray(layout?.nodes)) return
    const nodes = layout.nodes.filter(node => node?.type === 'image' || node?.type === 'logo')
    if (!nodes.length) return
    hasImages.value = true
    loading.value = true
    for (const node of nodes) {
      if (!isPrintImageReference(node)) throw new Error('Invalid print image reference')
      const existing = resolved.get(node.resourceId)
      if (!existing) {
        resolved.set(node.resourceId, await loadPrintDesignImage(props.tenantCode, props.templateId, node,
          props.versionId, request.signal))
      } else if (existing.resourceSha256 !== node.resourceSha256) {
        throw new Error('Conflicting print image reference')
      }
    }
    request.signal.throwIfAborted()
    images.value = [...resolved.values()]
  } catch {
    for (const image of resolved.values()) URL.revokeObjectURL(image.url)
    if (!request.signal.aborted) failed.value = true
  } finally {
    loading.value = false
  }
})
</script>

<style scoped>
.history-images { display: flex; flex-wrap: wrap; gap: 12px; }
.history-images img { max-width: 180px; max-height: 140px; object-fit: contain; }
</style>
