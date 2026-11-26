import { del, download, get, getBlob, post } from './http';
import type { PageParams, PageResult } from './types';

/** 文件信息,与后端 FileVO 同口径。 */
export interface FileVO {
  fileId: number;
  tenantId: number;
  /** 已清洗路径与控制字符的原始文件名 */
  fileName: string;
  ext: string | null;
  contentType: string | null;
  size: number;
  /** sftp | s3 */
  storageType: string;
  bizType: string | null;
  /** 文件类型,内置字典 sys_file_type 的值,business=业务文件、platform=平台文件、avatar=头像 */
  fileType: string;
  bizId: number | null;
  uploadBy: number | null;
  uploadByName: string | null;
  createTime: string | null;
}

export interface FileQuery extends PageParams {
  /** 文件名,模糊匹配 */
  fileName?: string;
  /** 业务域标签,精确匹配 */
  bizType?: string;
  /** 文件类型,内置字典 sys_file_type 的值,精确匹配 */
  fileType?: string;
}

export function pageFiles(query: FileQuery): Promise<PageResult<FileVO>> {
  return get<PageResult<FileVO>>('/system/file/page', query);
}

export function pagePlatformFiles(query: FileQuery): Promise<PageResult<FileVO>> {
  return get<PageResult<FileVO>>('/platform/file/page', query);
}

/** 平台面原始字节:跨租户窄窗口,后端仅放行 fileType=platform 的行;预览与下载共用,权限同列表码 */
export function fetchPlatformFileBlob(fileId: number): Promise<Blob> {
  return getBlob(`/platform/file/${fileId}/raw`);
}

export function downloadPlatformFile(file: FileVO): Promise<void> {
  return download(`/platform/file/${file.fileId}/raw`, {}, file.fileName);
}

/**
 * FormData 走唯一 axios 实例:实例未设全局 JSON 头,axios 会按 multipart 自动带 boundary。
 * fileType 取内置字典 sys_file_type 的字典值;本口是租户面,不传后端归业务文件 business,
 * platform 与 avatar 两种值一律被后端拒(前者只准平台面写,后者只准自助头像口写)。
 */
export function uploadFile(
  file: File,
  fileType?: string,
  bizType?: string,
  bizId?: number,
): Promise<FileVO> {
  const form = new FormData();
  form.append('file', file);
  if (fileType) form.append('fileType', fileType);
  if (bizType) form.append('bizType', bizType);
  if (bizId !== undefined) form.append('bizId', String(bizId));
  return post<FileVO>('/system/file/upload', form);
}

/** 平台面上传:落库固定 fileType=platform,权限码 platform:file:upload,不接收 fileType 参数 */
export function uploadPlatformFile(file: File, bizType?: string): Promise<FileVO> {
  const form = new FormData();
  form.append('file', file);
  if (bizType) form.append('bizType', bizType);
  return post<FileVO>('/platform/file/upload', form);
}

export function deleteFile(fileId: number): Promise<void> {
  return del<void>(`/system/file/${fileId}`);
}

/**
 * 下载走 GET raw:blob 场景复用 http.ts 已有的 Content-Disposition 解析与 JSON 信封回退判断,
 * 不自建 fetch 直连。
 */
export function downloadFile(file: FileVO): Promise<void> {
  return download(`/system/file/${file.fileId}/raw`, {}, file.fileName);
}

/** 预览取原始字节:与下载同端点同权限(system:file:download),格式解析全在浏览器内完成。 */
export function fetchFileBlob(fileId: number): Promise<Blob> {
  return getBlob(`/system/file/${fileId}/raw`);
}

/** 本人头像:只要求登录;未设置时后端回 204,前端拿到空 Blob 即回退姓名缩写。 */
export function fetchMyAvatar(): Promise<Blob> {
  return getBlob('/system/file/avatar');
}

/** 本人头像上传:后端固定 bizType/fileType=avatar(字典内置值),仅收 JPG/PNG/GIF/WEBP 且限 2MB。 */
export function uploadMyAvatar(file: File): Promise<FileVO> {
  const form = new FormData();
  form.append('file', file);
  return post<FileVO>('/system/file/avatar', form);
}
