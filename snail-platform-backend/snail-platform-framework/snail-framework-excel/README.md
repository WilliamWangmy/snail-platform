# snail-framework-excel

Excel 读写单点：导出把已筛好的行数据写成 xlsx 直接挂到 HTTP 响应；导入把上传的表格流按 `@ExcelProperty` 头类读成行 Bean 列表。

业务侧不碰 fastexcel API，换库只改这一处。

- 所属工程：[`snail-platform-backend`](../../pom.xml)
- 基础包名：`com.snail.platform.framework.excel`
- 版本：`0.0.1` ｜ License：[MIT](../../../LICENSE)

## 这个模块负责什么

**负责**：

- xlsx 写出：表头由导出行类的 `@ExcelProperty` 声明，行数据原样写入；
- 公式注入转义：字符串单元格命中 `= + - @ 制表符 回车` 前缀即前置单引号，全平台导出在本出口一次覆盖；
- xlsx 读取：只读第一个 sheet，行数上限由调用方传入，超限与解析失败统一转业务拒绝；
- 响应头：`Content-Type` 为 xlsx MIME，文件名 `标题_yyyyMMddHHmmss.xlsx`，UTF-8 编码的
  `Content-Disposition`（含 `filename*=UTF-8''` 供现代浏览器使用）；
- 写出失败不吞：异常交给全局处理器记日志，浏览器侧拿到残缺文件自行重试。

**不负责**：

| 事情 | 归谁 |
| --- | --- |
| 导出数据筛选、权限、分页/全量口径 | 各业务 Service |
| 导出/导入操作留痕 | `@OperLog(businessType = EXPORT)` + `snail-framework-log` |
| 导入行数上限的具体口径 | 各业务调用方按业务尺度传入（如 `UserService` 的导入上限） |
| 模板下载 | 不单独提供；业务用空行 `write` 即可生成（如"用户导入模板"） |
| 单元格样式定制 | 当前不提供 |
| 文件存储 | `snail-framework-storage` |

## 在平台中的位置

```
Controller（导出端点,标 @OperLog(EXPORT)）
   ├─ Service 查数、筛权限、组装导出行
   └─ ExcelExporter.write(response, title, ExportRow.class, rows)
          └─ fastexcel（FormulaSafeStringConverter 转义）──▶ HttpServletResponse 输出流

Controller（导入端点）
   └─ ExcelImporter.read(multipart 输入流, ImportRow.class, maxRows)
          └─ fastexcel（RowCollector 收集）──▶ List<ImportRow>
                超限/解析失败 ──▶ BizException 400
```

## 包结构

```
com.snail.platform.framework.excel
├── ExcelExporter.java   唯一导出入口（静态工具类,内嵌 FormulaSafeStringConverter）
└── ExcelImporter.java   唯一导入入口（静态工具类,内嵌 RowCollector 监听器）
```

## 整体设计

### 调用契约

```java
public static <T> void write(HttpServletResponse response, String title,
                             Class<T> headType, List<T> rows) throws IOException

public static <T> List<T> read(InputStream input, Class<T> headType, int maxRows) throws IOException
```

- `headType`：带 `cn.idev.excel.annotation.ExcelProperty` 注解的普通 JavaBean（**不是 record**——
  fastexcel 按 getter/setter 反射装配），导出/导入同一要求；
- `rows`：已按业务口径筛好，本模块不做任何过滤、排序或截断；
- `title`：同时作为文件名前缀与 sheet 名（sheet 名自动清洗非法字符并截断到 31 字符）；
- `maxRows`：单次导入行数上限，超限即拒；空表返回空列表，"没有数据"算不算错误由业务侧裁决；
- 每次导出独立写响应流，不支持多次追加。

### 公式注入转义

单元格文本以 `= + - @ \t \r` 开头时，Excel/WPS 打开即按公式执行（`=HYPERLINK`、DDE 等），
导出数据里的用户可控字段是标准攻击面。`FormulaSafeStringConverter` 在本出口注册一次，
命中即前置单引号强制按文本处理，全平台导出统一生效，业务侧无感。

### 与留痕的关系

导出/导入自身是操作，端点必须标 `@OperLog(businessType = BusinessType.EXPORT)`。
`OperLogAspect` 对 `byte[]`/`Resource` 响应只记"[二进制响应]"占位文案，不会把文件内容写进 `sys_oper_log`。

## 详细设计：按类

| 类 | 职责 | 关键约束 |
| --- | --- | --- |
| [`ExcelExporter`](src/main/java/com/snail/platform/framework/excel/ExcelExporter.java) | 写 xlsx 到响应 | 静态工具类；`headType` 必须是 JavaBean；行集已筛好；文件名时间戳 `yyyyMMddHHmmss`；sheet 名清洗；公式注入经内嵌 `FormulaSafeStringConverter` 统一转义 |
| [`ExcelImporter`](src/main/java/com/snail/platform/framework/excel/ExcelImporter.java) | 读 xlsx 成行 Bean | 静态工具类；只读第一个 sheet；`RowCollector` 超限即拒；监听器抛出的业务拒绝解包后原样上抛保住文案；解析失败统一 400 |

## 配置项

本模块无配置项。

## 使用方式

```java
// 导出（Controller 标留痕注解,Service 筛好行数据）
@OperLog(module = "操作日志", businessType = BusinessType.EXPORT)
@PreAuthorize("hasAuthority('system:log:export')")
@GetMapping("/export")
public void export(OperLogQuery query, HttpServletResponse response) throws IOException {
    List<OperLogExportRow> rows = operLogService.exportRows(query);
    ExcelExporter.write(response, "操作日志", OperLogExportRow.class, rows);
}

// 模板下载：空行 write 即模板
ExcelExporter.write(response, "用户导入模板", UserImportRow.class, List.of());

// 导入
List<UserImportRow> rows = ExcelImporter.read(input, UserImportRow.class, IMPORT_ROW_LIMIT);

// 行类必须是 JavaBean，字段由 @ExcelProperty 声明表头
public class OperLogExportRow {
    @ExcelProperty("操作时间")
    private LocalDateTime operTime;
    // getter/setter ...
}
```

## 验证手段

- 本模块无独立单测；
- 导出/导入链路由业务侧覆盖：操作日志与登录日志导出（`OperLogController` / `LoginLogController`）、
  用户导入模板下载与导入（`UserService`，`UserImportRow`）；
- 全量回归：在 `snail-platform-backend` 执行 `mvn test`。

## 已知边界与注意事项

- **导入是全量收集**：行数据整体收进内存列表，上限由调用方传入，超限即拒；
  导入是低频管理操作，内存可控，不分批消费；
- **导出/导入行不能用 record**：fastexcel 按 getter/setter 反射，record 无法作为表头类；
- **不支持样式定制**：列宽、颜色、合并单元格等未封装；需要时先扩本模块，不允许业务直接引 fastexcel；
- **全量导出有内存风险**：`rows` 为内存列表，超大导出应先做分页/分批策略；
- **写出失败不可回滚**：响应已提交一半时只能让浏览器侧重试，服务端记录为未预期异常；
- **文件名已做 UTF-8 编码**：中文标题无需调用方再处理。
