package com.snail.platform.function.storage.controller;

import com.snail.platform.framework.core.response.PageResult;
import com.snail.platform.framework.core.response.R;
import com.snail.platform.function.storage.dto.FileQuery;
import com.snail.platform.function.storage.dto.FileVO;
import com.snail.platform.function.storage.dto.StorageUsageVO;
import com.snail.platform.function.storage.service.FileQuotaService;
import com.snail.platform.function.storage.service.FileStorageService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.io.InputStream;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * 职责:平台文件入口——跨租户文件检索与租户存储用量统计,平台管理动作的读侧豁免(withoutTenant 窄窗口,
 * TenantContextHolder 登记的第三类路径)。
 * 上游:平台文件页面与租户详情抽屉;下游:FileStorageService.platformPage/platformDownload、FileQuotaService.usage。
 */
@Tag(name = "平台文件")
@RestController
@RequestMapping("/platform/file")
public class FilePlatformController {

    /** 文件服务 */
    private final FileStorageService fileStorageService;

    /** 存储配额服务:租户存储用量的聚合出口(与配额校验同口径,D-05) */
    private final FileQuotaService fileQuotaService;

    public FilePlatformController(FileStorageService fileStorageService, FileQuotaService fileQuotaService) {
        this.fileStorageService = fileStorageService;
        this.fileQuotaService = fileQuotaService;
    }

    @PreAuthorize("hasAuthority('platform:file:list')")
    @Operation(summary = "文件分页(跨租户,仅平台文件)")
    @GetMapping("/page")
    public R<PageResult<FileVO>> page(@Valid FileQuery query) {
        return R.ok(fileStorageService.platformPage(query));
    }

    @PreAuthorize("hasAuthority('platform:file:list')")
    @Operation(summary = "平台文件原始字节(跨租户窄窗口,后端仅放行 fileType=platform;预览与下载共用)")
    @GetMapping("/{fileId}/raw")
    public ResponseEntity<StreamingResponseBody> raw(@PathVariable Long fileId) {
        FileStorageService.StorageDownload download = fileStorageService.platformDownload(fileId);
        String fileName = download.file().getFileName();
        StreamingResponseBody body = output -> {
            // 流的生命周期覆盖到异步回写结束:复制完随 finally 关闭
            try (InputStream content = download.content()) {
                content.transferTo(output);
            }
        };
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, FileController.contentDisposition(fileName))
                .contentType(MediaType.parseMediaType(FileController.contentTypeOf(fileName)))
                .body(body);
    }

    @PreAuthorize("hasAuthority('platform:tenant:list')")
    @Operation(summary = "租户存储用量(总配额/已用/文件数,租户详情抽屉存储总览;权限挂租户读面,与详情统计同面)")
    @GetMapping("/tenant-usage/{tenantId}")
    public R<StorageUsageVO> tenantUsage(@PathVariable Long tenantId) {
        return R.ok(fileQuotaService.usage(tenantId));
    }
}
