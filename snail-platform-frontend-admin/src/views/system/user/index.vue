<script setup lang="ts">
/** 组件名与路由 meta.viewName 对应,多页签 KeepAlive include 依此缓存。 */
defineOptions({ name: 'SystemUser' });
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { ElMessage, ElMessageBox, ElTree, type FormInstance, type FormRules, type TreeNodeData, type UploadRawFile, type UploadUserFile } from 'element-plus';
import dayjs from 'dayjs';
import AppIcon from '@/components/AppIcon.vue';
import { fetchOrgTree, type OrgNode } from '@/api/org';
import { pageRoles, type RoleVO } from '@/api/role';
import {
  assignUserRoles,
  changeUserStatus,
  checkUsername,
  createUser,
  deleteUser,
  downloadImportTemplate,
  fetchUserIdentities,
  getUser,
  importUsers,
  pageUsers,
  resetUserPassword,
  updateUser,
  type UserIdentity,
  type UserImportResult,
  type UserQuery,
  type UserVO,
} from '@/api/user';
import { usePageList } from '@/composables/usePageList';
import { useAuthStore } from '@/stores/auth';
import { generatePassword, validatePassword } from '@/utils/password';
import PasswordHintInput from '@/components/PasswordHintInput.vue';
import RowActions, { type RowAction } from '@/components/RowActions.vue';

const auth = useAuthStore();

const query = reactive<UserQuery>({
  username: '',
  nickname: '',
  orgId: null,
  status: null,
});

const { rows, total, loading, pageNum, pageSize, refresh, search } = usePageList<UserVO>((page) =>
  pageUsers({ ...query, ...page }),
);

/* ------------------------------ 左树 / 工具条 ------------------------------ */

const treeRef = ref<InstanceType<typeof ElTree>>();
const treeKeyword = ref('');

/** 组织整棵已在内存,过滤走 ElTree 本地方法,不打后端。形参类型由 ElTree 的 filter-node-method 定死 */
function filterOrgNode(value: string, data: TreeNodeData): boolean {
  return !value || (data as OrgNode).name.includes(value);
}

watch(treeKeyword, (value) => treeRef.value?.filter(value));

/** orgId 是后端精确本级匹配:点父级只看直属挂靠用户,不含下级目录 */
function selectOrg(orgId: number | null): void {
  query.orgId = orgId;
  if (orgId === null) treeRef.value?.setCurrentKey(undefined);
  void search();
}

/** ElSegmented 的 v-model 不认 null,「全部」用 -1 占位再映射回 query.status */
const statusOptions = [
  { label: '全部', value: -1 },
  { label: '正常', value: 0 },
  { label: '停用', value: 1 },
];

const segStatus = computed<number>({
  get: () => query.status ?? -1,
  set: (value) => {
    query.status = value === -1 ? null : value;
    void search();
  },
});

/** 头像底色按登录名散列取 6 档渐变,同一用户刷新不变色 */
function avatarTone(username: string): string {
  let hash = 0;
  for (const ch of username) hash = (hash * 31 + ch.charCodeAt(0)) >>> 0;
  return `av-${hash % 6}`;
}

/** 脚注回显当前目录;全路径标签用 loadOrgs 建好的映射。UserQuery.orgId 是三态,undefined 也算未选中 */
const orgFootLabel = computed(() =>
  query.orgId == null ? '全部组织' : orgLabels.value.get(query.orgId) ?? '所选组织',
);

const orgTree = ref<OrgNode[]>([]);
const orgLabels = ref(new Map<number, string>());
const roleOptions = ref<RoleVO[]>([]);

/** 组织树只在持有 system:org:list 时取;拿不到就整列显示破折号,不猜名称。 */
async function loadOrgs(): Promise<void> {
  if (!auth.has('system:org:list')) return;
  orgTree.value = await fetchOrgTree();
  const map = new Map<number, string>();
  const walk = (nodes: OrgNode[], prefix: string): void => {
    for (const node of nodes) {
      const label = prefix ? `${prefix} / ${node.name}` : node.name;
      map.set(node.orgId, label);
      if (node.children.length) walk(node.children, label);
    }
  };
  walk(orgTree.value, '');
  orgLabels.value = map;
}

/** 角色下拉同样要 system:role:list;一页 200 条当全集用,角色数过 200 就得换成分页搜索。 */
async function loadRoles(): Promise<void> {
  if (!auth.has('system:role:list')) return;
  roleOptions.value = (await pageRoles({ pageNum: 1, pageSize: 200 })).rows;
}

onMounted(async () => {
  await Promise.all([refresh(), loadOrgs(), loadRoles()]);
});

/* -------------------------------- 新增 / 修改 ------------------------------- */

interface UserForm {
  username: string;
  /** 初始口令(P2-3):管理员自输或点生成,仅在新增态提交 */
  password: string;
  nickname: string;
  email: string;
  phone: string;
  orgId: number | null;
  remark: string;
  roleIds: number[];
}

const emptyForm: UserForm = {
  username: '',
  password: '',
  nickname: '',
  email: '',
  phone: '',
  orgId: null,
  remark: '',
  roleIds: [],
};

const formVisible = ref(false);
const formRef = ref<FormInstance>();
const editingId = ref<number | null>(null);
const form = reactive<UserForm>({ ...emptyForm });
const saving = ref(false);

/** 与后端 UserCreateRequest 的 @Pattern 同口径;失焦占用查询前先过它,脏输入不打接口 */
const USERNAME_PATTERN = /^[A-Za-z0-9_.@-]+$/;

/** 与后端 UserCreateRequest 的注解同口径,超限在前端先拦住;必填口径按需求收紧:除备注外全部必填 */
const rules = computed<FormRules<UserForm>>(() => ({
  username:
    editingId.value === null
      ? [
          { required: true, message: '请输入登录名', trigger: 'blur' },
          { min: 3, max: 30, message: '登录名长度 3-30', trigger: 'blur' },
          { pattern: USERNAME_PATTERN, message: '登录名只允许字母、数字、下划线、点、@、连字符', trigger: 'blur' },
          {
            // 失焦即查占用(全表口径,含已删行);保存时后端仍会再拦一次,防两人同时提交同名。
            // 用回调式而非 async:EP 的 FormItemRule 校验器签名是同步 void,Promise 返回值过不了类型
            validator: (_rule: unknown, value: string, callback: (error?: Error) => void) => {
              if (!value || !USERNAME_PATTERN.test(value)) {
                callback();
                return;
              }
              checkUsername(value)
                .then((taken) => callback(taken ? new Error('登录名已被占用') : undefined))
                .catch(() => callback());
            },
            trigger: 'blur',
          },
        ]
      : [],
  password:
    editingId.value === null
      ? [
          { required: true, message: '请输入初始密码', trigger: 'blur' },
          {
            // 强度口径与后端 PasswordPolicy 同值,由 validatePassword 单点承载
            validator: (_rule: unknown, value: string, callback: (error?: Error) => void) => {
              const message = validatePassword(value);
              callback(message ? new Error(message) : undefined);
            },
            trigger: 'blur',
          },
        ]
      : [],
  nickname: [
    { required: true, message: '请输入显示名', trigger: 'blur' },
    { max: 30, message: '显示名过长', trigger: 'blur' },
  ],
  email: [
    { required: true, message: '请输入邮箱', trigger: 'blur' },
    { type: 'email', message: '邮箱格式不正确', trigger: 'blur' },
    { max: 50, message: '邮箱过长', trigger: 'blur' },
  ],
  phone: [
    { required: true, message: '请输入手机号', trigger: 'blur' },
    // 前端收紧为固定 11 位数字;后端仍是 max 20,松口径不改,防止其他入口复用契约被误伤
    { pattern: /^\d{11}$/, message: '手机号必须为 11 位数字', trigger: 'blur' },
  ],
  orgId: [{ required: true, message: '请选择所属组织', trigger: 'change' }],
  // 角色只在新增态展示;无 system:role:list 权限时拿不到角色列表、字段隐藏,此时不拦截
  roleIds:
    editingId.value === null && roleOptions.value.length
      ? [{ type: 'array', required: true, message: '请至少选择一个角色', trigger: 'change' }]
      : [],
  remark: [{ max: 500, message: '备注过长', trigger: 'blur' }],
}));

/** 手机号输入即清洗:剔除非数字并截断到 11 位,粘贴超长内容也会被就地裁掉 */
function sanitizePhone(): void {
  form.phone = form.phone.replace(/\D/g, '').slice(0, 11);
}

/** 复制成功的瞬时反馈:图标短暂变 ✓,1.6s 后还原 */
const copiedField = ref<'form' | 'reset' | 'import' | null>(null);
let copyTimer: ReturnType<typeof setTimeout> | undefined;

/** 口令敏感,只进剪贴板不落日志;非安全上下文(如 http 内网直连)时降级为手动复制 */
async function copyPassword(value: string, field: 'form' | 'reset' | 'import'): Promise<void> {
  if (!value) {
    ElMessage.warning('还没有可复制的密码,请先点刷新图标生成');
    return;
  }
  try {
    await navigator.clipboard.writeText(value);
    copiedField.value = field;
    window.clearTimeout(copyTimer);
    copyTimer = window.setTimeout(() => (copiedField.value = null), 1600);
    ElMessage.success('密码已复制到剪贴板');
  } catch {
    ElMessage.error('复制失败,请手动选中复制');
  }
}

function openCreate(): void {
  editingId.value = null;
  Object.assign(form, emptyForm);
  formVisible.value = true;
}

/** 修改态只回填档案五列:username/password 后端契约里没有,清空是为了不让它们出现在提交里 */
function openEdit(row: UserVO): void {
  editingId.value = row.userId;
  Object.assign(form, {
    ...emptyForm,
    nickname: row.nickname,
    email: row.email ?? '',
    phone: row.phone ?? '',
    orgId: row.orgId,
    remark: row.remark ?? '',
  });
  formVisible.value = true;
}

/** 新增与修改共用弹窗,靠 editingId 分流;口令只在新增态提交 */
async function submitForm(): Promise<void> {
  const valid = await formRef.value?.validate().catch(() => false);
  if (!valid) return;
  saving.value = true;
  try {
    const text = (value: string): string | null => value.trim() || null;
    if (editingId.value === null) {
      await createUser({
        username: form.username.trim(),
        password: form.password,
        nickname: form.nickname.trim(),
        email: text(form.email),
        phone: text(form.phone),
        orgId: form.orgId,
        remark: text(form.remark),
        roleIds: form.roleIds,
      });
      // 初始口令由管理员自输(P2-3),线下转交本人;响应只回新用户ID
      ElMessage.success('已新增用户,请把初始口令线下告知本人');
    } else {
      await updateUser(editingId.value, {
        nickname: form.nickname.trim(),
        email: text(form.email),
        phone: text(form.phone),
        orgId: form.orgId,
        remark: text(form.remark),
      });
      ElMessage.success('已保存修改');
    }
    formVisible.value = false;
    await refresh();
  } finally {
    saving.value = false;
  }
}

/* --------------------------------- 启停 ----------------------------------- */

/** 状态列开关请求中的用户 ID:开关回弹等接口确认,期间禁再点防连翻 */
const statusBusy = ref<number | null>(null);

/** 就地翻牌不重取列表:后端同状态会提前返回,重复点不会多踢一次令牌版本。停自己由后端拒,开关不隐藏。 */
async function toggleStatus(row: UserVO): Promise<void> {
  if (statusBusy.value !== null) return;
  statusBusy.value = row.userId;
  try {
    const next = row.status === 0 ? 1 : 0;
    await changeUserStatus(row.userId, next);
    row.status = next;
    ElMessage.success(next === 0 ? '已启用' : '已停用');
  } finally {
    statusBusy.value = null;
  }
}

/* -------------------------------- 重置密码 -------------------------------- */

/** 重置口令弹窗(P2-3):新口令由管理员自输或点生成,提交后原密码与全部会话立即失效,线下转交本人 */
const resetVisible = ref(false);
const resetTarget = ref<UserVO | null>(null);
const resetPassword = ref('');
const resetting = ref(false);

function openResetPassword(row: UserVO): void {
  resetTarget.value = row;
  resetPassword.value = '';
  resetVisible.value = true;
}

function generateResetPassword(): void {
  resetPassword.value = generatePassword();
}

async function submitResetPassword(): Promise<void> {
  if (!resetTarget.value) return;
  const message = validatePassword(resetPassword.value);
  if (message) {
    ElMessage.warning(message);
    return;
  }
  resetting.value = true;
  try {
    await resetUserPassword(resetTarget.value.userId, resetPassword.value);
    ElMessage.success('密码已重置,原密码与全部登录会话已失效,请线下告知本人');
    resetVisible.value = false;
  } finally {
    resetting.value = false;
  }
}

/* -------------------------------- 分配角色 -------------------------------- */

const roleVisible = ref(false);
const roleTarget = ref<UserVO | null>(null);
const roleIds = ref<number[]>([]);

/** 列表行的 roleIds 是 null(后端不为列表回查授权),所以打开对话框前必须按详情再取一次 */
async function openAssignRoles(row: UserVO): Promise<void> {
  roleTarget.value = row;
  const detail = await getUser(row.userId);
  roleIds.value = detail.roleIds ?? [];
  roleVisible.value = true;
}

/** 全量覆盖:提交当前勾选集即最终态,空集就是清空授权 */
async function submitAssignRoles(): Promise<void> {
  const target = roleTarget.value;
  if (!target) return;
  await assignUserRoles(target.userId, roleIds.value);
  ElMessage.success(`已更新 ${target.username} 的角色`);
  roleVisible.value = false;
}

/* -------------------------------- 批量导入 -------------------------------- */

/**
 * 批量导入弹窗:口令与组织全批共用(文件只带五列档案,口令不入文件、组织不写 ID),
 * 后端全量校验、任一行不合法整批不入库并逐行回报原因——半截导入比整批拒绝更难善后。
 */
const importVisible = ref(false);
const importOrgId = ref<number | null>(null);
const importPassword = ref('');
const importFileList = ref<UploadUserFile[]>([]);
const importing = ref(false);
/** 非 null 且带 failures 时在弹窗里整表回显失败行;全部成功直接关弹窗刷新列表 */
const importResult = ref<UserImportResult | null>(null);

function openImport(): void {
  importOrgId.value = null;
  importPassword.value = '';
  importFileList.value = [];
  importResult.value = null;
  importVisible.value = true;
}

/** limit=1 下换文件:用新文件顶掉旧文件,不逼用户先点删除;on-exceed 给的是裸 File,收窄成 raw 形态 */
function replaceImportFile(files: File[]): void {
  const file = files[0];
  if (file) importFileList.value = [{ name: file.name, raw: file as UploadRawFile }];
}

/** 模板只带表头,列名即口径;不带示例数据,防止示例被照抄成真实账号 */
async function fetchTemplate(): Promise<void> {
  await downloadImportTemplate();
}

async function submitImport(): Promise<void> {
  const raw = importFileList.value[0]?.raw;
  if (!raw) {
    ElMessage.warning('请选择 xlsx 文件');
    return;
  }
  if (importOrgId.value == null) {
    ElMessage.warning('请选择所属组织');
    return;
  }
  const message = validatePassword(importPassword.value);
  if (message) {
    ElMessage.warning(message);
    return;
  }
  importing.value = true;
  try {
    const result = await importUsers(raw, importPassword.value, importOrgId.value);
    if (result.failures.length) {
      // 整批未入库:失败行回显在弹窗里,改完再传
      importResult.value = result;
      ElMessage.warning(`全部未导入,共 ${result.failures.length} 行不合法,请修正后重新上传`);
    } else {
      importResult.value = null;
      ElMessage.success(`已导入 ${result.successCount} 个用户,初始口令请线下告知本人`);
      importVisible.value = false;
      await refresh();
    }
  } finally {
    importing.value = false;
  }
}

/* --------------------------------- 删除 ----------------------------------- */

async function remove(row: UserVO): Promise<void> {
  const confirmed = await ElMessageBox.confirm(
    `删除用户 ${row.nickname}(${row.username})?该操作不可恢复。`,
    '删除确认',
    { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
  )
    .then(() => true)
    .catch(() => false);
  if (!confirmed) return;
  await deleteUser(row.userId);
  ElMessage.success('已删除');
  await refresh();
}

/** 行操作:权限不足的不占位,超过三个由 RowActions 折叠。 */
function actionsOf(row: UserVO): RowAction[] {
  return [
    { key: 'roles', label: '分配角色', show: auth.has('system:user:assign-role'), handler: () => { void openAssignRoles(row); } },
    { key: 'reset', label: '重置密码', show: auth.has('system:user:reset-password'), handler: () => openResetPassword(row) },
    { key: 'edit', label: '修改', show: auth.has('system:user:update'), handler: () => openEdit(row) },
    { key: 'identities', label: '第三方账号', show: auth.has('system:user:list'), handler: () => { void openIdentities(row); } },
    { key: 'delete', label: '删除', tone: 'danger', show: auth.has('system:user:delete'), handler: () => { void remove(row); } },
  ];
}

/* -------------------------------- 第三方账号(只读) -------------------------------- */

const identityVisible = ref(false);
const identityTarget = ref<UserVO | null>(null);
const identityLoading = ref(false);
/** 空数组 = 未绑定任何第三方身份 */
const identities = ref<UserIdentity[]>([]);

/** 来源编码展示名,与后端 login_type 同口径 */
const OAUTH_SOURCE_LABELS: Record<string, string> = { dingtalk: '钉钉', feishu: '飞书', wecom: '企业微信' };

/** 绑定列表随开随取:错绑排查要看最近登录时间,openId 原样展示便于与厂商后台核对 */
async function openIdentities(row: UserVO): Promise<void> {
  identityTarget.value = row;
  identityVisible.value = true;
  identityLoading.value = true;
  identities.value = [];
  try {
    identities.value = await fetchUserIdentities(row.userId);
  } finally {
    identityLoading.value = false;
  }
}

function formatTime(value: string | null): string {
  return value ? dayjs(value).format('YYYY-MM-DD HH:mm:ss') : '—';
}
</script>

<template>
  <div class="page">
    <div class="page-head">
      <div class="user-title">
        <span class="title-tile">
          <AppIcon
            name="users"
            :size="19"
          />
        </span>
        <div>
          <h1>用户管理</h1>
          <p>账号档案、组织归属与启停状态维护</p>
        </div>
      </div>
      <div class="head-actions">
        <ElButton
          v-permission="'system:user:import'"
          @click="openImport"
        >
          <AppIcon
            name="download"
            :size="15"
          />
          批量导入
        </ElButton>
        <ElButton
          v-permission="'system:user:create'"
          type="primary"
          @click="openCreate"
        >
          <AppIcon
            name="plus"
            :size="15"
          />
          新增用户
        </ElButton>
      </div>
    </div>

    <div class="dir">
      <ElCard
        v-if="orgTree.length"
        shadow="never"
        class="tree-card"
      >
        <div class="tree-head">
          <AppIcon
            name="grid"
            :size="14"
          />
          <h3>组织架构</h3>
        </div>
        <ElInput
          v-model="treeKeyword"
          placeholder="搜索组织"
          clearable
        >
          <template #prefix>
            <AppIcon
              name="search"
              :size="14"
            />
          </template>
        </ElInput>
        <div
          class="tnode-all"
          :class="{ on: query.orgId === null }"
          @click="selectOrg(null)"
        >
          全部组织
        </div>
        <div class="tree-scroll">
          <ElTree
            ref="treeRef"
            :data="orgTree"
            node-key="orgId"
            :props="{ label: 'name', children: 'children' }"
            :filter-node-method="filterOrgNode"
            :expand-on-click-node="false"
            default-expand-all
            highlight-current
            @node-click="(data: OrgNode) => selectOrg(data.orgId)"
          />
        </div>
      </ElCard>

      <ElCard
        shadow="never"
        class="table-card list-card"
      >
        <div class="list-toolbar">
          <ElInput
            v-model="query.username"
            class="tb-input"
            placeholder="登录名"
            clearable
            @keyup.enter="search"
            @clear="search"
          >
            <template #prefix>
              <AppIcon
                name="search"
                :size="14"
              />
            </template>
          </ElInput>
          <ElInput
            v-model="query.nickname"
            class="tb-input"
            placeholder="显示名"
            clearable
            @keyup.enter="search"
            @clear="search"
          />
          <span class="tb-divider" />
          <ElSegmented
            v-model="segStatus"
            :options="statusOptions"
          />
          <span class="spacer" />
          <button
            class="icon-btn"
            type="button"
            title="刷新列表"
            @click="refresh"
          >
            <AppIcon
              name="refresh"
              :size="16"
            />
          </button>
        </div>

        <ElTable
          v-loading="loading"
          :data="rows"
          row-key="userId"
        >
          <ElTableColumn
            label="用户"
            min-width="170"
          >
            <template #default="{ row }">
              <div class="ucell">
                <span
                  class="uavatar"
                  :class="avatarTone(row.username)"
                >{{ row.nickname?.charAt(0) || row.username.charAt(0) }}</span>
                <div class="uname">
                  {{ row.nickname }}
                </div>
              </div>
            </template>
          </ElTableColumn>
          <ElTableColumn
            label="登录名"
            min-width="130"
          >
            <template #default="{ row }">
              <span class="cell-mono">{{ row.username }}</span>
            </template>
          </ElTableColumn>
          <ElTableColumn
            label="手机号"
            min-width="140"
          >
            <template #default="{ row }">
              <span
                v-if="row.phone"
                class="cell-info"
              >
                <AppIcon
                  name="phone"
                  :size="13"
                />
                <span class="cell-mono">{{ row.phone }}</span>
              </span>
              <span
                v-else
                class="cell-dim"
              >—</span>
            </template>
          </ElTableColumn>
          <ElTableColumn
            label="邮箱"
            min-width="190"
            show-overflow-tooltip
          >
            <template #default="{ row }">
              <span
                v-if="row.email"
                class="cell-info"
              >
                <AppIcon
                  name="mail"
                  :size="13"
                />
                <span class="cell-mail">{{ row.email }}</span>
              </span>
              <span
                v-else
                class="cell-dim"
              >—</span>
            </template>
          </ElTableColumn>
          <ElTableColumn
            label="状态"
            width="96"
            align="center"
          >
            <template #default="{ row }">
              <ElSwitch
                v-if="auth.has('system:user:update')"
                :model-value="row.status === 0"
                :loading="statusBusy === row.userId"
                inline-prompt
                active-text="正常"
                inactive-text="停用"
                @change="toggleStatus(row as UserVO)"
              />
              <span
                v-else
                class="status-pill"
                :class="row.status === 0 ? 'success' : 'info'"
              >
                {{ row.status === 0 ? '正常' : '停用' }}
              </span>
            </template>
          </ElTableColumn>
          <ElTableColumn
            label="创建时间"
            width="164"
          >
            <template #default="{ row }">
              <span class="cell-mono cell-dim">{{ formatTime(row.createTime) }}</span>
            </template>
          </ElTableColumn>
          <ElTableColumn
            label="操作"
            width="188"
            align="center"
            fixed="right"
          >
            <template #default="{ row }">
              <RowActions :actions="actionsOf(row as UserVO)" />
            </template>
          </ElTableColumn>
          <template #empty>
            <ElEmpty
              description="没有匹配的用户"
              :image-size="72"
            />
          </template>
        </ElTable>

        <div class="table-footer">
          <span class="dir-hint">
            当前目录:{{ orgFootLabel }}
            <template v-if="query.orgId !== null">(仅本级)</template>
          </span>
          <ElPagination
            v-model:current-page="pageNum"
            v-model:page-size="pageSize"
            :total="total"
            :page-sizes="[10, 20, 50, 100]"
            layout="total, sizes, prev, pager, next, jumper"
            @change="refresh"
          />
        </div>
      </ElCard>
    </div>

    <ElDialog
      v-model="formVisible"
      :title="editingId === null ? '新增用户' : '修改用户'"
      width="640px"
    >
      <div
        v-if="editingId === null"
        class="form-banner"
      >
        <AppIcon
          name="alert"
          :size="14"
        />
        <span>除备注外均为必填项;初始口令创建成功后请线下告知本人</span>
      </div>
      <ElForm
        ref="formRef"
        :model="form"
        :rules="rules"
        label-position="top"
      >
        <div
          v-if="editingId === null"
          class="form-panel"
        >
          <div class="panel-head">
            <span class="panel-ico">
              <AppIcon
                name="lock"
                :size="13"
              />
            </span>
            <span class="panel-title">账号信息</span>
            <span class="panel-hint">登录名与初始密码创建后不可修改</span>
          </div>
          <div class="form-grid">
            <ElFormItem
              label="登录名"
              prop="username"
            >
              <ElInput
                v-model="form.username"
                placeholder="3-30 位,字母、数字或 _ . @ -"
              />
            </ElFormItem>
            <ElFormItem
              label="初始密码"
              prop="password"
            >
              <PasswordHintInput
                v-model="form.password"
                class="mono-pwd"
              >
                <template #suffix>
                  <button
                    class="pwd-action"
                    type="button"
                    title="重新生成"
                    @click="form.password = generatePassword()"
                  >
                    <AppIcon
                      name="refresh"
                      :size="15"
                    />
                  </button>
                  <button
                    class="pwd-action"
                    :class="{ 'is-done': copiedField === 'form' }"
                    type="button"
                    :title="copiedField === 'form' ? '已复制' : '复制密码'"
                    @click="copyPassword(form.password, 'form')"
                  >
                    <AppIcon
                      :name="copiedField === 'form' ? 'check' : 'copy'"
                      :size="15"
                    />
                  </button>
                </template>
              </PasswordHintInput>
            </ElFormItem>
          </div>
        </div>

        <div class="form-panel">
          <div class="panel-head">
            <span class="panel-ico">
              <AppIcon
                name="user"
                :size="13"
              />
            </span>
            <span class="panel-title">基本信息</span>
          </div>
          <div class="form-grid">
            <ElFormItem
              label="显示名"
              prop="nickname"
            >
              <ElInput
                v-model="form.nickname"
                placeholder="列表与通知中展示的名称"
              />
            </ElFormItem>
            <ElFormItem
              label="所属组织"
              prop="orgId"
            >
              <ElTreeSelect
                v-model="form.orgId"
                :data="orgTree"
                node-key="orgId"
                :props="{ label: 'name', children: 'children' }"
                check-strictly
                placeholder="请选择组织"
                class="full"
              />
            </ElFormItem>
            <ElFormItem
              v-if="roleOptions.length && editingId === null"
              label="角色"
              prop="roleIds"
              class="span-2"
            >
              <ElSelect
                v-model="form.roleIds"
                multiple
                collapse-tags
                placeholder="请至少选择一个角色"
                class="full"
              >
                <ElOption
                  v-for="role in roleOptions"
                  :key="role.roleId"
                  :label="role.roleName"
                  :value="role.roleId"
                />
              </ElSelect>
            </ElFormItem>
          </div>
        </div>

        <div class="form-panel">
          <div class="panel-head">
            <span class="panel-ico">
              <AppIcon
                name="phone"
                :size="13"
              />
            </span>
            <span class="panel-title">联系方式</span>
          </div>
          <div class="form-grid">
            <ElFormItem
              label="手机号"
              prop="phone"
            >
              <ElInput
                v-model="form.phone"
                maxlength="11"
                show-word-limit
                placeholder="11 位手机号"
                @input="sanitizePhone"
              />
            </ElFormItem>
            <ElFormItem
              label="邮箱"
              prop="email"
            >
              <ElInput
                v-model="form.email"
                placeholder="name@example.com"
              />
            </ElFormItem>
          </div>
        </div>

        <ElFormItem
          label="备注(选填)"
          prop="remark"
          class="remark-item"
        >
          <ElInput
            v-model="form.remark"
            type="textarea"
            :rows="2"
            maxlength="500"
            show-word-limit
            placeholder="选填,最多 500 字"
          />
        </ElFormItem>
      </ElForm>
      <template #footer>
        <ElButton @click="formVisible = false">
          取消
        </ElButton>
        <ElButton
          type="primary"
          :loading="saving"
          @click="submitForm"
        >
          保存
        </ElButton>
      </template>
    </ElDialog>

    <ElDialog
      v-model="importVisible"
      title="批量导入用户"
      width="640px"
    >
      <div class="form-banner">
        <AppIcon
          name="alert"
          :size="14"
        />
        <span>口令与组织全批共用;任一行不合法即整批不入库,失败原因会逐行回显</span>
      </div>
      <ElForm label-position="top">
        <div class="form-panel">
          <div class="panel-head">
            <span class="panel-ico">
              <AppIcon
                name="lock"
                :size="13"
              />
            </span>
            <span class="panel-title">本批参数</span>
            <span class="panel-hint">初始口令不入文件,导入成功后请线下告知本人</span>
          </div>
          <div class="form-grid">
            <ElFormItem label="所属组织(全批共用)">
              <ElTreeSelect
                v-model="importOrgId"
                :data="orgTree"
                node-key="orgId"
                :props="{ label: 'name', children: 'children' }"
                check-strictly
                placeholder="请选择组织"
                class="full"
              />
            </ElFormItem>
            <ElFormItem label="初始口令(全批共用)">
              <PasswordHintInput
                v-model="importPassword"
                class="mono-pwd"
                placeholder="导入用户统一使用的初始口令"
              >
                <template #suffix>
                  <button
                    class="pwd-action"
                    type="button"
                    title="重新生成"
                    @click="importPassword = generatePassword()"
                  >
                    <AppIcon
                      name="refresh"
                      :size="15"
                    />
                  </button>
                  <button
                    class="pwd-action"
                    :class="{ 'is-done': copiedField === 'import' }"
                    type="button"
                    :title="copiedField === 'import' ? '已复制' : '复制密码'"
                    @click="copyPassword(importPassword, 'import')"
                  >
                    <AppIcon
                      :name="copiedField === 'import' ? 'check' : 'copy'"
                      :size="15"
                    />
                  </button>
                </template>
              </PasswordHintInput>
            </ElFormItem>
          </div>
        </div>
        <div class="form-panel">
          <div class="panel-head">
            <span class="panel-ico">
              <AppIcon
                name="download"
                :size="13"
              />
            </span>
            <span class="panel-title">导入文件</span>
            <ElButton
              link
              type="primary"
              @click="fetchTemplate"
            >
              下载模板
            </ElButton>
          </div>
          <ElUpload
            v-model:file-list="importFileList"
            drag
            accept=".xlsx"
            :auto-upload="false"
            :limit="1"
            :on-exceed="replaceImportFile"
          >
            <AppIcon
              name="download"
              :size="28"
            />
            <div class="el-upload__text">
              拖拽 xlsx 到此处,或 <em>点击选择文件</em>
            </div>
          </ElUpload>
        </div>
        <template v-if="importResult?.failures.length">
          <ElAlert
            type="error"
            :closable="false"
            show-icon
            title="以下行不合法,本批全部未入库;修正后重新上传即可"
          />
          <ElTable
            :data="importResult.failures"
            size="small"
            max-height="220"
            class="import-fail-table"
          >
            <ElTableColumn
              prop="rowNum"
              label="行号"
              width="70"
              align="center"
            />
            <ElTableColumn
              prop="username"
              label="登录名"
              width="160"
            />
            <ElTableColumn
              prop="reason"
              label="原因"
            />
          </ElTable>
        </template>
      </ElForm>
      <template #footer>
        <ElButton @click="importVisible = false">
          取消
        </ElButton>
        <ElButton
          type="primary"
          :loading="importing"
          @click="submitImport"
        >
          开始导入
        </ElButton>
      </template>
    </ElDialog>

    <ElDialog
      v-model="resetVisible"
      :title="`重置密码 · ${resetTarget?.nickname ?? ''}`"
      width="420px"
    >
      <ElAlert
        type="warning"
        :closable="false"
        show-icon
        title="提交后原密码与全部登录会话立即失效,新口令请线下告知本人。"
      />
      <PasswordHintInput
        v-model="resetPassword"
        class="pwd-reset mono-pwd"
        placeholder="输入新口令或点刷新图标生成"
      >
        <template #suffix>
          <button
            class="pwd-action"
            type="button"
            title="重新生成"
            @click="generateResetPassword"
          >
            <AppIcon
              name="refresh"
              :size="15"
            />
          </button>
          <button
            class="pwd-action"
            :class="{ 'is-done': copiedField === 'reset' }"
            type="button"
            :title="copiedField === 'reset' ? '已复制' : '复制密码'"
            @click="copyPassword(resetPassword, 'reset')"
          >
            <AppIcon
              :name="copiedField === 'reset' ? 'check' : 'copy'"
              :size="15"
            />
          </button>
        </template>
      </PasswordHintInput>
      <template #footer>
        <ElButton @click="resetVisible = false">
          取消
        </ElButton>
        <ElButton
          type="primary"
          :loading="resetting"
          @click="submitResetPassword"
        >
          确认重置
        </ElButton>
      </template>
    </ElDialog>

    <ElDialog
      v-model="roleVisible"
      :title="`分配角色 · ${roleTarget?.nickname ?? ''}`"
      width="420px"
    >
      <ElSelect
        v-model="roleIds"
        multiple
        placeholder="请选择角色"
        class="full"
      >
        <ElOption
          v-for="role in roleOptions"
          :key="role.roleId"
          :label="`${role.roleName}(${role.roleCode})`"
          :value="role.roleId"
        />
      </ElSelect>
      <template #footer>
        <ElButton @click="roleVisible = false">
          取消
        </ElButton>
        <ElButton
          type="primary"
          @click="submitAssignRoles"
        >
          保存
        </ElButton>
      </template>
    </ElDialog>

    <ElDialog
      v-model="identityVisible"
      :title="`第三方账号 · ${identityTarget?.nickname ?? ''}`"
      width="520px"
    >
      <ElAlert
        v-if="!identityLoading && identities.length === 0"
        :closable="false"
        show-icon
        title="该用户未绑定任何第三方身份;绑定在首次扫码登录成功后自动建立。"
      />
      <div
        v-else
        v-loading="identityLoading"
        class="identity-list"
      >
        <div
          v-for="identity in identities"
          :key="identity.id"
          class="identity-item"
        >
          <div class="identity-head">
            <b>{{ OAUTH_SOURCE_LABELS[identity.source] ?? identity.source }}</b>
            <span>{{ identity.nickname ?? '—' }}</span>
          </div>
          <div class="identity-line">
            {{ identity.openId }}
          </div>
          <div class="identity-line">
            绑定于 {{ formatTime(identity.createTime) }}
            <template v-if="identity.lastLoginTime">
              · 最近登录 {{ formatTime(identity.lastLoginTime) }}
            </template>
          </div>
        </div>
      </div>
      <template #footer>
        <ElButton @click="identityVisible = false">
          关闭
        </ElButton>
      </template>
    </ElDialog>
  </div>
</template>

<style scoped>
.full {
  width: 100%;
}

/* ------------------------------ 页头标题块 ------------------------------ */

.page-head {
  align-items: center;
  margin-bottom: 16px;
}

.user-title {
  display: flex;
  align-items: center;
  gap: 13px;
  min-width: 0;
}

.title-tile {
  display: grid;
  place-items: center;
  flex: none;
  width: 42px;
  height: 42px;
  border-radius: 13px;
  color: #fff;
  background: linear-gradient(135deg, #17b697, #0c8a70);
  box-shadow:
    inset 0 0 0 1px rgba(255, 255, 255, 0.2),
    0 6px 16px rgba(var(--app-primary-rgb), 0.3);
}

.user-title h1 {
  margin: 0;
  font-size: 19px;
  letter-spacing: -0.02em;
}

.user-title p {
  margin: 3px 0 0;
  color: var(--app-muted);
  font-size: 12px;
}

/* -------------------------------- 左树右表 -------------------------------- */

.dir {
  display: flex;
  flex: 1;
  gap: 16px;
  min-height: 0;
  align-items: stretch;
}

.tree-card {
  display: flex;
  flex: none;
  flex-direction: column;
  width: 252px;
}

.tree-card :deep(.el-card__body) {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 10px;
  min-height: 0;
  padding: 15px 12px 12px;
}

.tree-head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 4px;
}

.tree-head h3 {
  margin: 0;
  color: var(--app-ink);
  font-size: 13.5px;
}

.tree-head .app-icon {
  color: var(--app-primary);
}

.tree-scroll {
  flex: 1;
  overflow: auto;
  min-height: 0;
}

.tnode-all {
  display: flex;
  align-items: center;
  height: 32px;
  padding: 0 10px;
  border-radius: 9px;
  color: var(--app-ink);
  font-size: 13px;
  cursor: pointer;
  user-select: none;
}

.tnode-all:hover {
  background: var(--app-soft);
}

.tnode-all.on {
  background: rgba(var(--app-primary-rgb), 0.1);
  color: var(--app-primary);
  font-weight: 600;
}

.tree-card :deep(.el-tree) {
  --el-tree-node-hover-bg-color: var(--app-soft);
  background: transparent;
  font-size: 13px;
}

.tree-card :deep(.el-tree-node__content) {
  height: 32px;
  border-radius: 8px;
}

.tree-card :deep(.el-tree-node.is-current > .el-tree-node__content),
.tree-card :deep(.el-tree-node:focus > .el-tree-node__content) {
  background: rgba(var(--app-primary-rgb), 0.1);
  color: var(--app-primary);
  font-weight: 600;
}

/* 全局 .page > .table-card 命不中嵌套层,这里自带弹性铺满 + 卡内滚动 */
.list-card {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
}

.list-toolbar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  padding: 13px 18px;
  border-bottom: 1px solid var(--app-line);
}

.tb-input {
  width: 178px;
}

.tb-divider {
  width: 1px;
  height: 18px;
  background: var(--app-line);
}

.spacer {
  flex: 1;
}

.list-toolbar :deep(.el-segmented) {
  --el-segmented-bg-color: var(--app-soft-2);
  --el-segmented-color: var(--app-muted);
  --el-segmented-item-selected-bg-color: var(--app-card);
  --el-segmented-item-selected-color: var(--app-primary);
  font-size: 12.5px;
}

.list-toolbar :deep(.el-segmented__item-selected) {
  border-radius: 7px;
  box-shadow: 0 1px 4px rgba(16, 61, 57, 0.14);
}

/* -------------------------------- 单元格 -------------------------------- */

.ucell {
  display: flex;
  align-items: center;
  gap: 11px;
  min-width: 0;
}

.uavatar {
  display: grid;
  place-items: center;
  flex: none;
  width: 34px;
  height: 34px;
  border-radius: 11px;
  color: #fff;
  font-size: 13.5px;
  font-weight: 650;
  box-shadow:
    inset 0 0 0 1px rgba(255, 255, 255, 0.25),
    0 3px 8px rgba(16, 61, 57, 0.14);
}

.av-0 {
  background: linear-gradient(135deg, #17b697, #0c8a70);
}

.av-1 {
  background: linear-gradient(135deg, #ecb766, #d9963b);
}

.av-2 {
  background: linear-gradient(135deg, #6b9cc6, #4b7fa9);
}

.av-3 {
  background: linear-gradient(135deg, #e78a80, #d2635b);
}

.av-4 {
  background: linear-gradient(135deg, #96b1cc, #7c9ab8);
}

.av-5 {
  background: linear-gradient(135deg, #5fbd8d, #3f9c6e);
}

.uname {
  color: var(--app-ink);
  font-size: 13px;
  font-weight: 650;
  line-height: 1.2;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cell-info {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.cell-info .app-icon {
  flex: none;
  color: var(--app-muted);
}

.cell-mail {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12.5px;
}

.cell-mono {
  font-family: var(--app-font-mono);
  font-size: 12.5px;
}

.cell-dim {
  color: var(--app-muted);
  opacity: 0.75;
}

.dir-hint {
  font-size: 11.5px;
}

.import-fail-table {
  margin-top: 10px;
}

/* 弹窗面板/横幅/口令动作等公共样式在 styles/index.css 的「弹窗表单套件」一节,全局单点维护 */
.pwd-reset {
  margin-top: 12px;
}

.identity-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-height: 60px;
}

.identity-item {
  padding: 10px 14px;
  border: 1px solid var(--el-border-color);
  border-radius: 8px;
}

.identity-head {
  display: flex;
  justify-content: space-between;
  font-size: 14px;
}

.identity-head span {
  color: var(--el-text-color-secondary);
}

.identity-line {
  margin-top: 4px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  word-break: break-all;
}
</style>
