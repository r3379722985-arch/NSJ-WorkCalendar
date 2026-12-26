package com.nsj.workcalendar.guard.todo

import android.content.Context
import com.nsj.workcalendar.guard.data.CalendarRepository
import com.nsj.workcalendar.guard.data.YearCalendar
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**

备忘录与待办事项统一本地数据源（纯离线、线程安全、文件原子写入、损坏文件隔离保护）。

关键保障：

1.

主界面、桌面小组件、跨天广播共享同一单例与同一物理文件；

2.

当本地存储文件损坏或存在部分损坏条目时，绝不静默返回空列表后直接覆写，

会立即将原始损坏文件隔离备份为 <filename>.corrupt.<timestamp>，备份失败时拒绝覆写原文件；

3.

提供带快照缓存的工作日判定函数，避免列表与桌面小组件渲染时高频重复读盘与反序列化；

4.

小组件一键完成与 App 内完成/取消完成共用同一套核心状态流转逻辑。
*/
class TodoMemoStore private constructor(
private val storageFile: File
) {

data class DaySyncResult(
val resetRecurringCount: Int,
val autoArchivedCount: Int
) {
val changed: Boolean
get() = resetRecurringCount > 0 || autoArchivedCount > 0
}

sealed class ImportResult {
data class Success(val importedCount: Int, val totalCount: Int) : ImportResult()
data class Error(val message: String, val cause: Throwable? = null) : ImportResult()
}

private enum class ParseStatus {
VALID,
PARTIAL_CORRUPT,
CORRUPT
}

private data class ParseOutcome(
val items: List<TodoMemoItem>,
val status: ParseStatus,
val reason: String = ""
)

private val lock = Any()
private val listeners = CopyOnWriteArrayList<() -> Unit>()

private var cachedItems: List<TodoMemoItem>? = null
private var cachedLastModifiedMs: Long = -1L
private var cachedFileLength: Long = -1L

// 损坏文件隔离保护状态（防止重复备份或未经备份直接覆写）
private var lastLoadCorrupted: Boolean = false
private var lastCorruptBackupFile: File? = null
private var backedUpCorruptSignature: Pair<Long, Long>? = null

// 工作日查询快照缓存（仅当底层日历快照变化时重建）
private val workdayCacheLock = Any()
private var cachedCalendarSnapshot: Map<Int, YearCalendar>? = null
private var cachedWorkdayMap: ConcurrentHashMap<LocalDate, Boolean> = ConcurrentHashMap()

fun addChangeListener(listener: () -> Unit) {
listeners.addIfAbsent(listener)
}

fun removeChangeListener(listener: () -> Unit) {
listeners.remove(listener)
}

/**

最近一次加载是否检测到本地存储文件损坏。
*/
fun isLastLoadCorrupted(): Boolean = synchronized(lock) { lastLoadCorrupted }

/**

最近一次生成的损坏文件隔离备份路径（若未发生损坏则为 null）。
*/
fun getLastCorruptBackupFile(): File? = synchronized(lock) { lastCorruptBackupFile }

/**

获取带内存缓存的工作日判定函数：

每次调用仅向 CalendarRepository 读取一次当前日历快照，后续在列表、月视图或 42 格小组件

渲染过程中的高频日期查询全部命中 O(1) 内存缓存，零重复磁盘读取与 JSON 反序列化。
*/
fun getCachedWorkdayPredicate(repo: CalendarRepository): (LocalDate) -> Boolean {
val calendars = repo.getAllCalendars()
return getCachedWorkdayPredicate(calendars)
}

/**

基于日历表快照获取带缓存的工作日判定函数（兼容纯 JVM 单元测试）。
*/
fun getCachedWorkdayPredicate(calendars: Map<Int, YearCalendar>): (LocalDate) -> Boolean {
val cacheMap = synchronized(workdayCacheLock) {
if (cachedCalendarSnapshot !== calendars && cachedCalendarSnapshot != calendars) {
cachedCalendarSnapshot = calendars
cachedWorkdayMap = ConcurrentHashMap()
}
cachedWorkdayMap
}
return { date ->
cacheMap.getOrPut(date) {
val yearCal = calendars[date.year]
if (yearCal != null) {
CalendarRepository.resolveDayInfo(date, yearCal).isEffectiveWorkingDay
} else {
TodoRecurrenceEngine.isDefaultWeekday(date)
}
}
}
}

fun invalidateWorkdayCache() {
synchronized(workdayCacheLock) {
cachedCalendarSnapshot = null
cachedWorkdayMap = ConcurrentHashMap()
}
}

private fun notifyChanged() {
listeners.forEach { listener ->
try {
listener()
} catch (_: Throwable) {
}
}
}

fun getAll(includeArchived: Boolean = true): List<TodoMemoItem> = synchronized(lock) {
val all = loadItemsLocked()
if (includeArchived) all else all.filter { !it.archived }
}

fun getActiveItems(): List<TodoMemoItem> = getAll(includeArchived = false)

fun getArchivedItems(): List<TodoMemoItem> = synchronized(lock) {
loadItemsLocked().filter { it.archived }
.sortedByDescending { it.archivedAtEpochMs ?: it.updatedAtEpochMs }
}

fun getPinnedNotes(includeArchived: Boolean = false): List<TodoMemoItem> = synchronized(lock) {
loadItemsLocked()
.filter { it.type == TodoItemType.PINNED_NOTE && (includeArchived || !it.archived) }
.sortedWith(
compareBy<TodoMemoItem> { it.completed }
.thenByDescending { it.pinned }
.thenByDescending { it.updatedAtEpochMs }
)
}

fun getById(id: String): TodoMemoItem? = synchronized(lock) {
loadItemsLocked().firstOrNull { it.id == id }
}

/**

统一计算条目的有效操作日期（小组件与 App 主界面共用）：

一次性待办与置顶便签：固定以 [today] 记录操作日；

周期性任务：若 [today] 发生则取 [today]，否则取下一次发生日（与小组件顺延展示的 targetDate 对齐）。
*/
fun resolveEffectiveActionDate(
item: TodoMemoItem,
today: LocalDate = LocalDate.now(),
isWorkday: (LocalDate) -> Boolean
): LocalDate {
if (!item.isRecurring) return today
if (TodoRecurrenceEngine.occursOn(item, today, isWorkday)) return today
return TodoRecurrenceEngine.findNextOccurrence(item, today, isWorkday) ?: today
}

/**

统一判断条目在当前视图下是否已完成（小组件与 App 主界面共用）。
*/
fun isEffectivelyCompleted(
item: TodoMemoItem,
today: LocalDate = LocalDate.now(),
isWorkday: (LocalDate) -> Boolean
): Boolean {
if (!item.isRecurring) return item.completed
val actionDate = resolveEffectiveActionDate(item, today, isWorkday)
return item.isCompletedOn(actionDate)
}

/**

新增或更新条目（同步锁内执行读-改-写，写入前确保任何已损坏文件已完成隔离备份）。
*/
fun upsert(
item: TodoMemoItem,
nowEpochMs: Long = System.currentTimeMillis()
): TodoMemoItem {
val normalized = item.normalized()
require(normalized.title.isNotBlank()) { "标题不能为空" }

val saved = synchronized(lock) {
val list = loadItemsLocked().toMutableList()
ensureCorruptFileSafelyBackedUpLocked(nowEpochMs)
val idx = list.indexOfFirst { it.id == normalized.id }
val finalItem = if (idx >= 0) {
val existing = list[idx]
normalized.copy(
createdAtEpochMs = existing.createdAtEpochMs,
updatedAtEpochMs = nowEpochMs
)
} else {
normalized.copy(
createdAtEpochMs = normalized.createdAtEpochMs.takeIf { it > 0L } ?: nowEpochMs,
updatedAtEpochMs = nowEpochMs
)
}
if (idx >= 0) {
list[idx] = finalItem
} else {
list.add(finalItem)
}
writeItemsAtomicLocked(list)
finalItem
}
notifyChanged()
return saved
}

fun delete(id: String): Boolean {
val removed = synchronized(lock) {
val list = loadItemsLocked().toMutableList()
val didRemove = list.removeAll { it.id == id }
if (didRemove) {
ensureCorruptFileSafelyBackedUpLocked()
writeItemsAtomicLocked(list)
}
didRemove
}
if (removed) notifyChanged()
return removed
}

/**

切换置顶状态（即时落盘）。
*/
fun togglePinned(
id: String,
nowEpochMs: Long = System.currentTimeMillis()
): TodoMemoItem? {
val updated = synchronized(lock) {
val list = loadItemsLocked().toMutableList()
val idx = list.indexOfFirst { it.id == id }
if (idx < 0) return@synchronized null
ensureCorruptFileSafelyBackedUpLocked(nowEpochMs)
val current = list[idx]
val next = current.copy(
pinned = !current.pinned,
updatedAtEpochMs = nowEpochMs
)
list[idx] = next
writeItemsAtomicLocked(list)
next
}
if (updated != null) notifyChanged()
return updated
}

/**

一键勾选完成 / 取消完成（即时落盘，小组件与 App 内严格共用）：

周期性任务仅更新 [onDate] 对应的 completedDates，始终保持全局 completed = false；

一次性待办与置顶便签切换 completed 与 completedAtEpochMs，取消完成时自动解除归档态。
*/
fun toggleCompleted(
id: String,
onDate: LocalDate = LocalDate.now(),
nowEpochMs: Long = System.currentTimeMillis()
): TodoMemoItem? {
val updated = synchronized(lock) {
val list = loadItemsLocked().toMutableList()
val idx = list.indexOfFirst { it.id == id }
if (idx < 0) return@synchronized null
ensureCorruptFileSafelyBackedUpLocked(nowEpochMs)

val current = list[idx]
val next = applyToggleCompleted(current, onDate, nowEpochMs)
list[idx] = next
writeItemsAtomicLocked(list)
next
}
if (updated != null) notifyChanged()
return updated
}

/**

基于工作日历自动解析有效操作日期并切换完成态（保证主界面与小组件对未来周期任务操作完全一致）。
*/
fun toggleCompletedForEffectiveDate(
id: String,
today: LocalDate = LocalDate.now(),
isWorkday: (LocalDate) -> Boolean,
nowEpochMs: Long = System.currentTimeMillis()
): TodoMemoItem? {
val updated = synchronized(lock) {
val list = loadItemsLocked().toMutableList()
val idx = list.indexOfFirst { it.id == id }
if (idx < 0) return@synchronized null
ensureCorruptFileSafelyBackedUpLocked(nowEpochMs)

 val current = list[idx]
 val actionDate = resolveEffectiveActionDate(current, today, isWorkday)
 val next = applyToggleCompleted(current, actionDate, nowEpochMs)
 list[idx] = next
 writeItemsAtomicLocked(list)
 next


}
if (updated != null) notifyChanged()
return updated
}

private fun applyToggleCompleted(
current: TodoMemoItem,
onDate: LocalDate,
nowEpochMs: Long
): TodoMemoItem {
val dateKey = onDate.toString()
return if (current.isRecurring) {
val mutableDates = current.completedDates.toMutableSet()
val nowDone = if (mutableDates.contains(dateKey)) {
mutableDates.remove(dateKey)
false
} else {
mutableDates.add(dateKey)
true
}
current.copy(
completed = false,
completedDates = mutableDates,
completedAtEpochMs = if (nowDone) nowEpochMs else current.completedAtEpochMs,
updatedAtEpochMs = nowEpochMs
)
} else {
val nextCompleted = !current.completed
val mutableDates = current.completedDates.toMutableSet()
if (nextCompleted) {
mutableDates.add(dateKey)
} else {
mutableDates.remove(dateKey)
}
current.copy(
completed = nextCompleted,
completedDates = mutableDates,
completedAtEpochMs = if (nextCompleted) nowEpochMs else null,
archived = if (nextCompleted) current.archived else false,
archivedAtEpochMs = if (nextCompleted) current.archivedAtEpochMs else null,
updatedAtEpochMs = nowEpochMs
)
}
}

/**

手动归档或取消归档。
*/
fun setArchived(
id: String,
archived: Boolean,
nowEpochMs: Long = System.currentTimeMillis()
): TodoMemoItem? {
val updated = synchronized(lock) {
val list = loadItemsLocked().toMutableList()
val idx = list.indexOfFirst { it.id == id }
if (idx < 0) return@synchronized null
ensureCorruptFileSafelyBackedUpLocked(nowEpochMs)
val current = list[idx]
val next = current.copy(
archived = archived,
archivedAtEpochMs = if (archived) nowEpochMs else null,
updatedAtEpochMs = nowEpochMs
)
list[idx] = next
writeItemsAtomicLocked(list)
next
}
if (updated != null) notifyChanged()
return updated
}

/**

30 天自动归档：将已完成超过 [days] 天的非周期性条目自动归档。
*/
fun autoArchiveCompletedOlderThan(
days: Long = AUTO_ARCHIVE_DAYS,
nowEpochMs: Long = System.currentTimeMillis()
): Int {
val archivedCount = synchronized(lock) {
val list = loadItemsLocked()
if (lastLoadCorrupted && list.isEmpty()) return@synchronized 0
val (nextList, count) = applyAutoArchive(list, days, nowEpochMs)
if (count > 0) {
ensureCorruptFileSafelyBackedUpLocked(nowEpochMs)
writeItemsAtomicLocked(nextList)
}
count
}
if (archivedCount > 0) notifyChanged()
return archivedCount
}

/**

跨天同步：安全重置异常的周期性完成标记 + 执行 30 天自动归档，绝不误清空一次性待办，

且在本地文件损坏状态下绝不覆写原文件。
*/
fun syncForNewDay(
today: LocalDate = LocalDate.now(),
nowEpochMs: Long = System.currentTimeMillis(),
autoArchiveDays: Long = AUTO_ARCHIVE_DAYS
): DaySyncResult {
val result = synchronized(lock) {
val current = loadItemsLocked()
if (lastLoadCorrupted && current.isEmpty()) {
return@synchronized DaySyncResult(resetRecurringCount = 0, autoArchivedCount = 0)
}
val (afterReset, resetCount) = TodoRecurrenceEngine.resetRecurringForNewDay(current, today)
val (afterArchive, archivedCount) = applyAutoArchive(afterReset, autoArchiveDays, nowEpochMs)
if (resetCount > 0 || archivedCount > 0) {
ensureCorruptFileSafelyBackedUpLocked(nowEpochMs)
writeItemsAtomicLocked(afterArchive)
}
DaySyncResult(resetRecurringCount = resetCount, autoArchivedCount = archivedCount)
}
if (result.changed) notifyChanged()
return result
}

/**

纯本地关键词搜索：匹配标题、正文、标签展示名与标签编码（忽略大小写，安全处理空字符串与首尾空格）。
*/
fun search(
keyword: String,
includeArchived: Boolean = false,
tagFilter: TodoTag? = null,
typeFilter: TodoItemType? = null
): List<TodoMemoItem> {
val query = keyword.trim()
val snapshot = getAll(includeArchived = includeArchived)
return snapshot
.asSequence()
.filter { item ->
if (tagFilter != null && item.tag != tagFilter) return@filter false
if (typeFilter != null && item.type != typeFilter) return@filter false
if (query.isEmpty()) return@filter true
item.title.contains(query, ignoreCase = true) ||
item.content.contains(query, ignoreCase = true) ||
item.tag.label.contains(query, ignoreCase = true) ||
item.tag.code.contains(query, ignoreCase = true)
}
.sortedWith(
compareBy<TodoMemoItem> { it.archived }
.thenBy { !it.isRecurring && it.completed }
.thenByDescending { it.isEffectivePinned }
.thenByDescending { it.updatedAtEpochMs }
)
.toList()
}

/**

导出全部待办与备忘录为格式化 JSON 字符串。
*/
fun exportJson(nowEpochMs: Long = System.currentTimeMillis()): String = synchronized(lock) {
TodoJsonCodec.serializeList(loadItemsLocked(), exportedAtEpochMs = nowEpochMs, prettyIndent = 2)
}

/**

带严格校验的容错导入：

先在内存中完成完整 JSON 结构与字段校验；

任何损坏/非法 JSON 直接返回 ImportResult.Error 且绝对不修改或清空原数据。
*/
fun importJson(
rawJson: String,
replaceExisting: Boolean = true
): ImportResult {
val parsed = try {
TodoJsonCodec.deserializeListStrict(rawJson)
} catch (e: Exception) {
return ImportResult.Error(e.message ?: "导入 JSON 校验失败", e)
}

val totalCount = synchronized(lock) {
val current = loadItemsLocked()
ensureCorruptFileSafelyBackedUpLocked()
val nextList = if (replaceExisting) {
parsed
} else {
val merged = LinkedHashMap<String, TodoMemoItem>()
current.forEach { merged[it.id] = it }
parsed.forEach { merged[it.id] = it }
merged.values.toList()
}
writeItemsAtomicLocked(nextList)
nextList.size
}
notifyChanged()
return ImportResult.Success(importedCount = parsed.size, totalCount = totalCount)
}

/**

严格导入（失败时抛出 IllegalArgumentException，且绝不清空原数据）。
*/
fun importJsonOrThrow(
rawJson: String,
replaceExisting: Boolean = true
): Int {
return when (val res = importJson(rawJson, replaceExisting)) {
is ImportResult.Success -> res.importedCount
is ImportResult.Error -> throw IllegalArgumentException(res.message, res.cause)
}
}

// ---- 内部持久化、损坏隔离备份与原子写入 ----

private fun applyAutoArchive(
items: List<TodoMemoItem>,
days: Long,
nowEpochMs: Long
): Pair<List<TodoMemoItem>, Int> {
var count = 0
val next = items.map { item ->
if (item.isEligibleForAutoArchive(nowEpochMs, days)) {
count++
item.copy(
archived = true,
archivedAtEpochMs = nowEpochMs,
updatedAtEpochMs = nowEpochMs
)
} else {
item
}
}
return next to count
}

private fun parseRawStorageFile(raw: String): ParseOutcome {
val trimmed = raw.trim()
if (trimmed.isEmpty()) {
return ParseOutcome(emptyList(), ParseStatus.CORRUPT, "本地待办文件内容为空")
}
val root = try {
JSONObject(trimmed)
} catch (e: Exception) {
return ParseOutcome(emptyList(), ParseStatus.CORRUPT, "本地待办 JSON 语法损坏: ${e.message}")
}
if (!root.has("items") || root.isNull("items")) {
return ParseOutcome(emptyList(), ParseStatus.CORRUPT, "本地待办缺少 items 字段")
}
val arr = try {
root.getJSONArray("items")
} catch (e: Exception) {
return ParseOutcome(emptyList(), ParseStatus.CORRUPT, "本地待办 items 字段不是数组")
}

 val result = ArrayList<TodoMemoItem>(arr.length())
 val seenIds = HashSet<String>(arr.length())
 var droppedCount = 0
 for (i in 0 until arr.length()) {
     val obj = arr.optJSONObject(i)
     if (obj == null) {
         droppedCount++
         continue
     }
     val item = TodoMemoItem.fromJsonLenient(obj)
     if (item == null || !seenIds.add(item.id)) {
         droppedCount++
         continue
     }
     result.add(item)
 }

 return when {
     droppedCount == 0 -> ParseOutcome(result, ParseStatus.VALID)
     result.isEmpty() -> ParseOutcome(emptyList(), ParseStatus.CORRUPT, "全部 $droppedCount 条待办记录已损坏")
     else -> ParseOutcome(result, ParseStatus.PARTIAL_CORRUPT, "有 $droppedCount 条待办记录损坏")
 }


}

private fun loadItemsLocked(): List<TodoMemoItem> {
if (!storageFile.exists()) {
cachedItems = emptyList()
cachedLastModifiedMs = -1L
cachedFileLength = -1L
lastLoadCorrupted = false
backedUpCorruptSignature = null
return emptyList()
}
val lastMod = storageFile.lastModified()
val length = storageFile.length()
val existingCache = cachedItems
if (existingCache != null && lastMod == cachedLastModifiedMs && length == cachedFileLength) {
return existingCache
}

 val raw = try {
     storageFile.readText(Charsets.UTF_8)
 } catch (_: Exception) {
     lastLoadCorrupted = true
     backupCorruptFileIfNeededLocked(lastMod, length, System.currentTimeMillis())
     return existingCache ?: emptyList()
 }

 val outcome = parseRawStorageFile(raw)
 when (outcome.status) {
     ParseStatus.VALID -> {
         lastLoadCorrupted = false
         backedUpCorruptSignature = null
     }
     ParseStatus.PARTIAL_CORRUPT,
     ParseStatus.CORRUPT -> {
         lastLoadCorrupted = true
         backupCorruptFileIfNeededLocked(lastMod, length, System.currentTimeMillis())
     }
 }

 cachedItems = outcome.items
 cachedLastModifiedMs = lastMod
 cachedFileLength = length
 return outcome.items


}

private fun backupCorruptFileIfNeededLocked(
lastMod: Long,
length: Long,
nowEpochMs: Long
): File? {
if (!storageFile.exists()) return lastCorruptBackupFile
val signature = lastMod to length
val existingBackup = lastCorruptBackupFile
if (backedUpCorruptSignature == signature && existingBackup != null && existingBackup.exists()) {
return existingBackup
}
val parent = storageFile.parentFile ?: File(".")
if (!parent.exists()) {
parent.mkdirs()
}
var backupFile = File(parent, "${storageFile.name}.corrupt.$nowEpochMs")
var suffix = 1
while (backupFile.exists()) {
backupFile = File(parent, "${storageFile.name}.corrupt.${nowEpochMs}_$suffix")
suffix++
}
return try {
Files.copy(
storageFile.toPath(),
backupFile.toPath(),
StandardCopyOption.REPLACE_EXISTING
)
lastCorruptBackupFile = backupFile
backedUpCorruptSignature = signature
backupFile
} catch (_: Exception) {
null
}
}

/**

写前安全闸门：若当前物理文件处于损坏状态，必须确认已成功落盘 .corrupt.<timestamp> 备份后才允许覆盖；

若备份失败则直接抛出异常阻止写入，确保损坏原文件绝不被静默抹除。
*/
private fun ensureCorruptFileSafelyBackedUpLocked(nowEpochMs: Long = System.currentTimeMillis()) {
if (!lastLoadCorrupted || !storageFile.exists()) return
val backup = backupCorruptFileIfNeededLocked(
lastMod = storageFile.lastModified(),
length = storageFile.length(),
nowEpochMs = nowEpochMs
)
if (backup == null || !backup.exists()) {
throw IllegalStateException("本地待办数据文件已损坏且无法创建隔离备份，已拒绝覆写原文件")
}
}

private fun writeItemsAtomicLocked(items: List<TodoMemoItem>) {
val parent = storageFile.parentFile
if (parent != null && !parent.exists()) {
parent.mkdirs()
}
val payloadBytes = TodoJsonCodec.serializeList(items, prettyIndent = 0).toByteArray(Charsets.UTF_8)
val tmpFile = File(parent ?: File("."), "${storageFile.name}.tmp.${Thread.currentThread().id}")
var moved = false
try {
FileOutputStream(tmpFile).use { fos ->
fos.write(payloadBytes)
fos.flush()
try {
fos.fd.sync()
} catch (_: Exception) {
}
}
try {
Files.move(
tmpFile.toPath(),
storageFile.toPath(),
StandardCopyOption.REPLACE_EXISTING,
StandardCopyOption.ATOMIC_MOVE
)
} catch (_: AtomicMoveNotSupportedException) {
Files.move(
tmpFile.toPath(),
storageFile.toPath(),
StandardCopyOption.REPLACE_EXISTING
)
} catch (_: UnsupportedOperationException) {
Files.move(
tmpFile.toPath(),
storageFile.toPath(),
StandardCopyOption.REPLACE_EXISTING
)
}
moved = true
cachedItems = items.toList()
cachedLastModifiedMs = storageFile.lastModified()
cachedFileLength = storageFile.length()
lastLoadCorrupted = false
backedUpCorruptSignature = null
} finally {
if (!moved && tmpFile.exists()) {
try {
tmpFile.delete()
} catch (_: Exception) {
}
}
}
}

companion object {
private const val STORAGE_FILE_NAME = "nsj_todo_memo_store.json"
const val AUTO_ARCHIVE_DAYS = TodoMemoItem.AUTO_ARCHIVE_DEFAULT_DAYS

 @Volatile
 private var instance: TodoMemoStore? = null

 fun getInstance(context: Context): TodoMemoStore {
     return instance ?: synchronized(this) {
         instance ?: TodoMemoStore(
             File(context.applicationContext.filesDir, STORAGE_FILE_NAME)
         ).also { instance = it }
     }
 }

 /**
  * 供本地单元测试或独立隔离存储使用。
  */
 fun createForFile(file: File): TodoMemoStore = TodoMemoStore(file)


}
}
