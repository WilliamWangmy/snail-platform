<script setup lang="ts">
/** 组件名与路由 meta.viewName 对应,多页签 KeepAlive include 依此缓存。 */
defineOptions({ name: 'PlatformFile' });
import { onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import AppIcon from '@/components/AppIcon.vue';
import FilePreviewDialog from '@/components/FilePreviewDialog.vue';
import RowActions, { type RowAction } from '@/components/RowActions.vue';
import {
  downloadPlatformFile,
  fetchPlatformFileBlob,
  pagePlatformFiles,
  uploadPlatformFile,
  type FileQuery,
  type FileVO,
} from '@/api/file';
import { usePageList } from '@/composables/usePageList';
import { dateTime, fileSize } from '@/utils/format';

/** 后端 platformPage 已把口径收死为 fileType=platform,前端不再传也不需要类型筛选。 */
const query = reactive<FileQuery>({ fileName: '', bizType: '' });

const { rows, total, loading, pageNum, pageSize, refresh, search } = usePageList<FileVO>(
  (page) => pagePlatformFiles({ ...query, ...page }),
  20,
);

onMounted(() => {
  void refresh();
});

function reset(): void {
  query.fileName = '';
  query.bizType = '';
  void search();
}

/* --------------------------------- 上传 ----------------------------------- */

/** 直传:点上传按钮即开文件选择器;类型不在前端选——平台面后端固定落 platform(内置字典唯一可由本面写的值)。 */
const uploading = ref(false);

const fileInput = ref<HTMLInputElement | null>(null);

function pickFile(): void {
  fileInput.value?.click();
}

async function onFileChange(event: Event): Promise<void> {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  input.value = '';
  if (!file) return;
  uploading.value = true;
  try {
    await uploadPlatformFile(file);
    ElMessage.success('已上传');
    await refresh();
  } finally {
    uploading.value = false;
  }
}

/* --------------------------------- 预览 ----------------------------------- */

const previewVisible = ref(false);
const previewLoading = ref(false);
const previewName = ref('');
const previewFile = ref<File | null>(null);

/** 先开窗再取字节:大文件取回期间弹窗内有 loading,不是点了没反应。 */
async function handlePreview(row: FileVO): Promise<void> {
  previewName.value = row.fileName;
  previewFile.value = null;
  previewLoading.value = true;
  previewVisible.value = true;
  try {
    const blob = await fetchPlatformFileBlob(row.fileId);
    previewFile.value = new File([blob], row.fileName, { type: blob.type });
  } catch {
    // 拒绝理由 http 层已提示,这里只收窗
    previewVisible.value = false;
  } finally {
    previewLoading.value = false;
  }
}

function closePreview(): void {
  previewVisible.value = false;
  previewFile.value = null;
}

/* --------------------------------- 下载 ----------------------------------- */

async function handleDownload(row: FileVO): Promise<void> {
  await downloadPlatformFile(row);
  ElMessage.success('已开始下载');
}

/** 页面可见性已由 platform:file:list 收口,行内动作同码,不再单独判权限。 */
function rowActions(row: FileVO): RowAction[] {
  return [
    {
      key: 'preview',
      label: '预览',
      handler: () => void handlePreview(row),
    },
    {
      key: 'download',
      label: '下载',
      handler: () => void handleDownload(row),
    },
  ];
}
</script>

<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="eyebrow">
          PLATFORM FILES
        </div>
        <h1>平台文件</h1>
      </div>
      <div class="head-actions">
        <ElButton
          v-permission="'platform:file:upload'"
          type="primary"
          :loading="uploading"
          @click="pickFile"
        >
          <AppIcon
            name="plus"
            :size="15"
          />
          上传平台文件
        </ElButton>
      </div>
    </div>

    <input
      ref="fileInput"
      type="file"
      hidden
      @change="onFileChange"
    />

    <ElCard
      shadow="never"
      class="filter-card"
    >
      <ElForm
        inline
        class="filter-form"
        :model="query"
        @submit.prevent="search"
      >
        <ElFormItem label="文件名">
          <ElInput
            v-model="query.fileName"
            clearable
            placeholder="模糊匹配"
            style="width: 220px"
            @keyup.enter="search"
          >
            <template #prefix>
              <AppIcon
                name="search"
                :size="14"
              />
            </template>
          </ElInput>
        </ElFormItem>
        <ElFormItem label="业务域">
          <ElInput
            v-model="query.bizType"
            clearable
            placeholder="精确匹配,如 contract"
            style="width: 180px"
            @keyup.enter="search"
          />
        </ElFormItem>
        <ElFormItem>
          <ElButton @click="reset">
            重置
          </ElButton>
          <ElButton
            type="primary"
            @click="search"
          >
            查询
          </ElButton>
        </ElFormItem>
      </ElForm>
    </ElCard>

    <ElCard
      shadow="never"
      class="table-card"
    >
      <template #header>
        <div class="table-card-head">
          <h3>平台文件检索 <span>共 {{ total }} 条</span></h3>
        </div>
      </template>

      <ElTable
        v-loading="loading"
        :data="rows"
        row-key="fileId"
      >
        <ElTableColumn
          prop="tenantId"
          label="租户 ID"
          width="100"
        />
        <ElTableColumn
          prop="fileName"
          label="文件名"
          min-width="260"
          show-overflow-tooltip
        />
        <ElTableColumn
          label="大小"
          width="110"
          align="right"
        >
          <template #default="{ row }">
            {{ fileSize((row as FileVO).size) }}
          </template>
        </ElTableColumn>
        <ElTableColumn
          label="业务域"
          width="120"
        >
          <template #default="{ row }">
            {{ (row as FileVO).bizType ?? '—' }}
          </template>
        </ElTableColumn>
        <ElTableColumn
          label="上传时间"
          width="180"
        >
          <template #default="{ row }">
            {{ dateTime((row as FileVO).createTime) }}
          </template>
        </ElTableColumn>
        <ElTableColumn
          label="操作"
          width="130"
          align="center"
          fixed="right"
        >
          <template #default="{ row }">
            <RowActions :actions="rowActions(row as FileVO)" />
          </template>
        </ElTableColumn>
      </ElTable>

      <div class="table-footer">
        <ElPagination
          v-model:current-page="pageNum"
          v-model:page-size="pageSize"
          :total="total"
          :page-sizes="[20, 50, 100, 200]"
          layout="sizes, prev, pager, next"
          @change="refresh"
        />
      </div>
    </ElCard>

    <FilePreviewDialog
      :visible="previewVisible"
      :file-name="previewName"
      :file="previewFile"
      :loading="previewLoading"
      @closed="closePreview"
    />
  </div>
</template>
