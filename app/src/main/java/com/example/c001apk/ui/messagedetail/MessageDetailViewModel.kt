package com.example.c001apk.ui.messagedetail

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.c001apk.logic.model.MessageResponse
import com.example.c001apk.logic.model.OSSUploadPrepareModel
import com.example.c001apk.logic.model.OSSUploadPrepareResponse
import com.example.c001apk.logic.model.StringEntity
import com.example.c001apk.logic.repository.NetworkRepo
import com.example.c001apk.logic.repository.RecentEmojiRepo
import com.example.c001apk.util.Event
import com.example.c001apk.util.ImageUtil
import com.example.c001apk.util.MessageKit
import com.example.c001apk.util.MessageAccount
import com.example.c001apk.util.PrefManager
import com.google.gson.Gson
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * 私信聊天页。
 *
 * 会话有两种进入方式：
 * 1. 从会话列表点进来：已经有 ukey，直接拉历史；
 * 2. 从别人主页点「私信」进来：只有对方 uid，先分页查找已有会话，再拉历史；
 *    确认没有会话后才显示新聊天的空列表，发送仍由服务端隐式建立会话。
 *
 * ## 乐观发送（2026-10-30 改）
 *
 * 以前是「服务端确认后才上屏」✗ 点发送到看见自己那条要等一次网络往返
 * （实测 0.3~1s，弱网更久），体感像卡住 ✗
 *
 * 现在：点发送 ⇒ **立刻**插入一条 [ChatItem.STATE_SENDING] 的本地消息 ✓
 * 服务端成功 ⇒ 变 [ChatItem.STATE_SENT]（转圈消失）✓
 * 失败 ⇒ 变 [ChatItem.STATE_FAILED]（红色感叹号，点一下问是否重发）✓
 *
 * 关键细节：
 * - 本地消息的主键 [ChatItem.localId] **永远不变**，否则 DiffUtil 会当成删除+新增 ⇒ 闪一下 ✗
 * - 成功后把服务端 id 记进 [claimedIds] ⇒ 后续 `loadHistory` / 轮询不会再把同一条插一遍 ✓
 * - `loadHistory` 只覆盖「已确认」部分，**本地未确认的（发送中/失败）永远追加在末尾** ✓
 */
@HiltViewModel
class MessageDetailViewModel @Inject constructor(
    private val networkRepo: NetworkRepo,
    private val recentEmojiRepo: RecentEmojiRepo,
    @ApplicationContext private val appContext: Context
) : ViewModel() {

    /** 列表项 = 消息 + 发送状态（见 [ChatItem]） */
    val chatData = MutableLiveData<List<ChatItem>>()

    val toastText = MutableLiveData<Event<String>>()

    /**
     * 内部可变副本。所有增删改都在这里做，改完 [publish] 一次性抛给 UI ✓
     * （直接对 LiveData 反复 `value = value!!.toMutableList().also{...}` 会丢更新）
     */
    private val items = mutableListOf<ChatItem>()

    /**
     * 已被本地消息「认领」的服务端消息 id。
     * 发送成功后服务端会返回真实消息，`loadHistory` 再拉一遍就会重复 ✗
     * ⇒ 拉回来时把这些 id 过滤掉 ✓
     */
    private val claimedIds = HashSet<String>()

    /** 当前登录 uid（本地乐观消息的 fromuid 必须是它，否则气泡跑到左边 ✗） */
    private val myUid: String get() = PrefManager.uid

    /** 表情面板「最近」页的数据源，跟回复页共用同一张表 */
    val recentEmojiLiveData: LiveData<List<StringEntity>> = recentEmojiRepo.loadAllListLive()

    /** 首次进来「最近」是空的，面板要自动落到「默认」页（只做一次） */
    var isEmojiInit = true

    /** 表情用过就记一笔，下次排在「最近」里（跟回复页同一套逻辑，表最多留 27 条） */
    fun updateRecentEmoji(data: String) {
        viewModelScope.launch(Dispatchers.IO) {
            if (recentEmojiRepo.checkEmoji(data)) {
                recentEmojiRepo.updateEmoji(data, System.currentTimeMillis())
            } else {
                if (recentEmojiLiveData.value?.size == 27)
                    recentEmojiLiveData.value?.last()?.data?.let {
                        recentEmojiRepo.updateEmoji(it, data, System.currentTimeMillis())
                    }
                else
                    recentEmojiRepo.insertEmoji(StringEntity(data))
            }
        }
    }

    /** 调试用：长按「最近」清空记录（跟回复页一致，只在 debug 包挂上去） */
    fun deleteAllEmoji() {
        viewModelScope.launch(Dispatchers.IO) {
            recentEmojiRepo.deleteAll()
        }
    }

    /** OSS 上传准备就绪：带上 STS 凭证和**服务端分配的对象名**，交给页面去直传 */
    val uploadImage = MutableLiveData<Event<OSSUploadPrepareResponse.Data>>()

    /**
     * `showImage` 换来的签名地址缓存。auth_key 有效期约半小时，一次会话够用；
     * 列表来回滚动会反复 bind，不缓存的话每滚一次都要重新请求一遍。
     */
    private val picUrlCache = HashMap<String, MessageKit.MessagePic>()

    @Volatile var ukey = ""
    @Volatile var uid = ""

    private var opened = false
    private var openedAccount: MessageAccount? = null
    private var launchUkey = ""
    private var launchUid = ""
    @Volatile private var requestVersion = 0L
    private var historyJob: Job? = null
    private var moreJob: Job? = null
    private var readJob: Job? = null
    private var historyReady: ReadRequest? = null

    private data class ReadRequest(
        val version: Long,
        val account: MessageAccount,
        val peer: String,
        val ukey: String
    )

    private fun readRequest(): ReadRequest? {
        val account = MessageAccount.current() ?: return null
        if (opened && openedAccount != account) return null
        return ReadRequest(requestVersion, account, uid, ukey)
    }

    private fun isCurrent(request: ReadRequest): Boolean =
        request.version == requestVersion && request.account.isCurrent() &&
            request.peer == uid && request.ukey == ukey

    /** Called by Activity on every creation; retained state wins over the original empty key. */
    fun openConversation(ukey: String, uid: String) {
        val account = MessageAccount.current()
        if (opened && openedAccount == account && launchUkey == ukey && launchUid == uid) {
            if (historyJob?.isActive == true) return
            if (historyReady?.let(::isCurrent) == true) markRead() else loadHistory()
            return
        }
        requestVersion++
        historyJob?.cancel()
        moreJob?.cancel()
        readJob?.cancel()
        stopPolling()
        if (opened) {
            synchronized(items) { items.clear(); claimedIds.clear() }
            picUrlCache.clear()
            publish()
        }
        opened = true
        openedAccount = account
        launchUkey = ukey
        launchUid = uid
        this.ukey = ukey
        this.uid = uid
        historyReady = null
        loadingMore = false
        pollForbidden = false
        loadHistory()
    }

    /**
     * `/v6/message/chat` 的页码（从 1 开始）。
     *
     * 实测 `page` 参数**真的能翻页** ✓（2026-10-30，某个 22 条的会话：
     * page=1 回 20 条最新的、page=2 回剩下 2 条、page=3 回空）
     * —— 所以不用官方那套 `firstItem` / `lastItem` 游标 ✓ 页码简单够用 ✓
     */
    private var page = 1

    /** 还有没有更早的：服务端返回空页就置 false，之后不再请求 ✓ */
    private var hasMore = true

    /** 正在翻页（防止滚动时连打）*/
    private var loadingMore = false

    // ---------------------------------------------------------------- 列表发布

    /**
     * 列表发布。
     *
     * ⚠️ 加锁是必须的：轮询（IO 协程）会往后追加、发送回调（另一个 IO 协程）会改状态、
     * `loadHistory` 会整体替换 ✗ 三者可能**同时**动同一个 MutableList ⇒
     * `toList()` / `filter` 在迭代途中被改就抛 `ConcurrentModificationException` ✗
     */
    private fun publish() {
        chatData.postValue(synchronized(items) { items.toList() })
    }

    // ---------------------------------------------------------------- 加载历史

    /** Resolve UID-only entries before loading history. Duplicate in-flight loads are coalesced. */
    fun loadHistory() {
        val initial = readRequest()
        if (initial == null) {
            toastText.postValue(Event("加载聊天记录失败，请重新登录后重试"))
            return
        }
        if (historyJob?.isActive == true && activeHistory == initial) return
        historyJob?.cancel()
        moreJob?.cancel()
        readJob?.cancel()
        requestVersion++
        val request = initial.copy(version = requestVersion)
        activeHistory = request
        historyReady = null
        loadingMore = false
        page = 1
        hasMore = true
        historyJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            var current = request
            try {
                if (!isCurrent(current)) return@launch
                if (current.peer.isBlank()) {
                    toastText.postValue(Event("找不到对方用户"))
                    return@launch
                }
                if (current.ukey.isBlank()) {
                    val resolution = resolveConversation(current)
                    if (!isCurrent(current)) return@launch
                    when (resolution) {
                        is ConversationResolver.Resolution.Found -> {
                            ukey = resolution.ukey
                            current = current.copy(ukey = resolution.ukey)
                            activeHistory = current
                        }
                        ConversationResolver.Resolution.Missing -> {
                            synchronized(items) {
                                val pending = items.filter { it.isPending }
                                items.clear()
                                items.addAll(pending)
                            }
                            publish()
                            return@launch
                        }
                        is ConversationResolver.Resolution.Failure -> {
                            toastText.postValue(Event("加载聊天记录失败：无法查找已有会话"))
                            return@launch
                        }
                    }
                }
                val feed = networkRepo.getChatHistory(current.ukey, 1).first().getOrNull()
                if (!isCurrent(current)) return@launch
                if (feed == null || feed.data == null || (feed.status ?: 1) < 0 ||
                    (feed.error ?: 0) != 0 || !feed.message.isNullOrEmpty()) {
                    toastText.postValue(Event(feed?.message?.takeIf { it.isNotBlank() }
                        ?: "加载聊天记录失败"))
                    return@launch
                }
                synchronized(items) {
                    val server = feed.data
                        .filter { it.id.orEmpty().isBlank() || it.id.orEmpty() !in claimedIds }
                        .sortedBy { it.dateline }
                        .map { ChatItem(it.normalized()) }
                    val pending = items.filter { it.isPending }
                    items.clear()
                    items.addAll(server)
                    items.addAll(pending)
                }
                publish()
                historyReady = current
                markRead()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (isCurrent(current)) toastText.postValue(Event("加载聊天记录失败"))
            }
        }.also { it.start() }
    }

    private var activeHistory: ReadRequest? = null

    private suspend fun resolveConversation(request: ReadRequest): ConversationResolver.Resolution =
        ConversationResolver.resolve(request.account.uid, request.peer) { page, lastItem ->
            if (!isCurrent(request)) throw CancellationException("Conversation changed")
            val result = networkRepo.getMessage("/v6/message/list", page, lastItem).first()
            if (!isCurrent(request)) throw CancellationException("Conversation changed")
            result
        }

    /**
     * 往上翻页：加载更早的消息，**插到列表最前面** ✓
     *
     * 不整体重排（`.sortedBy`）——失败/发送中的本地消息 dateline 是"现在"，
     * 重排会把它们塞到中间 ✗ 直接 `addAll(0, …)` 既能保证顺序又不动末尾 ✓
     */
    fun loadMore() {
        if (loadingMore || !hasMore || ukey.isEmpty() || historyJob?.isActive == true) return
        val request = readRequest() ?: return
        loadingMore = true
        val next = page + 1
        moreJob = viewModelScope.launch {
            try {
                if (!isCurrent(request)) return@launch
                networkRepo.getChatHistory(request.ukey, next).collect { result ->
                    if (!isCurrent(request)) return@collect
                    val feed = result.getOrNull()
                    if (feed == null || !feed.message.isNullOrEmpty()) return@collect
                    val older = feed.data.orEmpty()
                        .filter { it.id.orEmpty().isNotBlank() }
                        .filter { it.id.orEmpty() !in claimedIds }
                        .map { it.normalized() }
                    if (older.isEmpty()) {
                        hasMore = false
                        return@collect
                    }
                    page = next
                    val known = synchronized(items) { items.map { it.key }.toHashSet() }
                    val add = older
                        .filter { ChatItem(it).key !in known }
                        .sortedBy { it.dateline }
                    if (add.isNotEmpty()) {
                        // 更早的插到前面；RecyclerView 会保住当前可见位置，不会跳 ✓
                        synchronized(items) { items.addAll(0, add.map { ChatItem(it) }) }
                        publish()
                    }
                }
            } finally {
                if (isCurrent(request)) loadingMore = false
            }
        }
    }

    // ---------------------------------------------------------------- 发送

    /**
     * 发文字。**立刻上屏**（转圈），再走网络。
     * 服务端返回失败也只是把那条标成「发送失败」，不丢内容 ✓
     */
    fun sendMessage(text: String) {
        val content = text.trim()
        if (content.isEmpty()) return
        enqueue(ChatItem.local(myUid = myUid, text = content))
    }

    /**
     * 图片走跟发动态同一套 OSS 直传：先 `ossUploadPrepare` 拿 STS 凭证和**服务端分配的对象名**，
     * 传完 OSS 再把这个对象名当 `message_pic` 发出去（见 [sendImageMessage]）。
     *
     * 与发动态的差别只有三个参数（2026-10-06 抓包核对）：bucket / dir 都是 `message`
     * ——图片落在私信专用桶 `coolapk-oss-message`，域名也是另一个；
     * `toUid` 必须填**对方** uid（动态那边传空串）。
     */
    fun prepareImageUpload(image: OSSUploadPrepareModel) {
        if (uid.isEmpty()) return
        val data = hashMapOf(
            "uploadBucket" to "message",
            "uploadDir" to "message",
            "is_anonymous" to "0",
            "uploadFileList" to Gson().toJson(listOf(image)),
            "toUid" to uid,
        )
        viewModelScope.launch(Dispatchers.IO) {
            networkRepo.postOSSUploadPrepare(data).collect { result ->
                val feed = result.getOrNull()
                if (feed == null) {
                    toastText.postValue(Event("图片上传准备失败"))
                    return@collect
                }
                if (!feed.message.isNullOrEmpty()) {
                    toastText.postValue(Event(feed.message.toString()))
                    return@collect
                }
                val prepared = feed.data
                if (prepared == null || prepared.fileInfo.isEmpty()) {
                    toastText.postValue(Event("图片上传准备失败"))
                    return@collect
                }
                uploadImage.postValue(Event(prepared))
            }
        }
    }

    /**
     * 图片已经传到 OSS，把服务端给的 `uploadFileName` 发出去。
     * `message_pic` 要**带前导斜杠**：prepare 返回的是 `message/2026/1006/xxx.png`，
     * 抓包里发出去的是 `/message/2026/1006/xxx.png`。
     *
     * @param localUri 相册里的本地 uri（`content://…`）—— 只用于**立刻显示缩略图** ✓
     */
    fun sendImageMessage(uploadFileName: String, localUri: String = "") {
        if (uploadFileName.isEmpty()) return
        val apiPic = "/$uploadFileName"
        enqueue(
            ChatItem.local(
                myUid = myUid,
                text = "",
                localPic = localUri,
                apiPic = apiPic
            )
        )
    }

    /** 把一条本地消息塞进列表（转圈）并开始发送 */
    private fun enqueue(local: ChatItem) {
        if (uid.isEmpty()) {
            toastText.postValue(Event("找不到对方用户"))
            return
        }
        synchronized(items) { items.add(local) }
        publish()
        doSend(local)
    }

    /** 真正的网络发送。成功/失败都只更新那一项的状态，**不重建列表** ✓ */
    private fun doSend(local: ChatItem) {
        val toUid = uid
        val sendAccount = MessageAccount.current()
        if (toUid.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            networkRepo.sendMessage(toUid, local.data.message, local.apiPic).collect { result ->
                val idx = synchronized(items) {
                    items.indexOfFirst { it.localId != null && it.localId == local.localId }
                }
                if (idx < 0) return@collect          // 用户已经退页面/列表被清空
                val feed = result.getOrNull()
                val ok = feed != null && feed.message.isNullOrEmpty()

                if (ok) {
                    // 服务端可能在 data 里回真实消息（官方签名是 Result<List<Entity>>），
                    // 有就采用它的 id/dateline；没有（data 为空或形状不对）也不影响：
                    // 本地那条直接标成已发送，后续轮询按 claimedIds 去重 ✓
                    val confirmed = feed?.data.orEmpty().lastOrNull { it.id.orEmpty().isNotBlank() }
                    synchronized(items) {
                        if (confirmed != null) {
                            claimedIds.add(confirmed.id.orEmpty())
                            items[idx] = items[idx].withData(
                                items[idx].data.copy(
                                    id = confirmed.id.orEmpty(),
                                    entityId = confirmed.entityId ?: confirmed.id.orEmpty(),
                                    dateline = confirmed.dateline.takeIf { it > 0 }
                                        ?: items[idx].data.dateline
                                )
                            )
                        }
                        items[idx] = items[idx].withState(ChatItem.STATE_SENT)
                    }
                    // 第一条消息发出去后服务端才建会话，这时 ukey 还是空的，回头认领一次
                    if (ukey.isEmpty() && sendAccount?.isCurrent() == true && uid == toUid) {
                        val request = readRequest()
                        val found = findUkeyByUid()
                        if (request != null && isCurrent(request)) ukey = found
                    }
                } else {
                    synchronized(items) { items[idx] = items[idx].withState(ChatItem.STATE_FAILED) }
                    feed?.message?.takeIf { it.isNotEmpty() }
                        ?.let { toastText.postValue(Event(it)) }
                }
                publish()
            }
        }
    }

    /**
     * 点红色感叹号 ⇒ 重发同一条。内容不丢（还在列表里 ✓），只是状态回到「发送中」。
     */
    fun retrySend(item: ChatItem) {
        val target = synchronized(items) {
            val idx = items.indexOfFirst { it.localId != null && it.localId == item.localId }
            if (idx < 0 || !items[idx].isFailed) return
            items[idx] = items[idx].withState(ChatItem.STATE_SENDING)
            items[idx]
        }
        publish()
        doSend(target)
    }

    /** 把失败的本地消息删掉（弹窗里选「删除」时用） */
    fun discardFailed(item: ChatItem) {
        synchronized(items) {
            val idx = items.indexOfFirst { it.localId != null && it.localId == item.localId }
            if (idx < 0 || !items[idx].isFailed) return
            items.removeAt(idx)
        }
        publish()
    }

    // ---------------------------------------------------------------- 图片

    /**
     * 气泡里的图片地址。`message_pic` 只是 OSS 对象名，CDN 裸地址会被 auth_key 挡，
     * 得先问 `showImage` 拿 302 出来的签名地址。结果按消息 id 缓存，见 [picUrlCache]。
     *
     * 顺便量一下图片原始宽高（跟地址一起缓存）：气泡要按真实比例撑开，
     * 不然横图竖图都按同一个占位尺寸显示，图片回来时列表会跳一下。
     */
    fun loadMessagePic(id: String, onReady: (MessageKit.MessagePic?) -> Unit) {
        picUrlCache[id]?.let {
            onReady(it)
            return
        }
        if (id.isEmpty()) {
            onReady(null)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val url = networkRepo.getMessagePicUrl(id).first().getOrNull()
            if (url.isNullOrEmpty()) {
                withContext(Dispatchers.Main) { onReady(null) }
                return@launch
            }
            val size = ImageUtil.loadImageSize(appContext, url)
            val pic = MessageKit.MessagePic(url, size?.first ?: 0, size?.second ?: 0)
            picUrlCache[id] = pic
            withContext(Dispatchers.Main) { onReady(pic) }
        }
    }

    // ---------------------------------------------------------------- 轮询收新消息

    /**
     * 轮询间隔。**这是自己定的**，不是从官方包里读出来的 ✗
     *
     * 官方用 `message/receive` 轮询（接口实测立即返回 ✗ 不是长轮询），
     * 但它的间隔混在混淆代码里没挖到 ⇒ 取 8 秒：够快、也不算激进 ✓
     * 请求量：8 秒 1 次 = 每小时 450 次/会话，单次响应约 1~2 KB ⇒ 很轻 ✓
     */
    private val pollIntervalMs = 8_000L

    /** 出错后的退避（不无限连打，避免风控 ✗） */
    private val pollBackoffMs = 20_000L

    private var pollJob: Job? = null

    /** 服务端明确说「无权查看」后就不再拉（见 [ApiService.receiveMessage] 的实测） */
    private var pollForbidden = false

    /**
     * 开始轮询（页面可见时调用，见 MessageDetailActivity.onStart）。
     *
     * 逻辑：取**本地最后一条真实消息 id** → `message/receive?id=` → 过滤出新的 → 追加。
     *
     * ⚠️ 三个必须做的过滤（都是实测踩过的）：
     * 1. `entityType == "message"` —— 返回里混着 `messageExt` 系统提示 ✗
     * 2. `id` 非空 —— `messageEmpty` 条目没有 id ✗（还会导致 NPE，见 AF.52）
     * 3. **按 key 去重** —— 接口语义是「>= id」，会把游标那条**本身也带回来** ✗；
     *    另外 `claimedIds` 里的是自己刚发出去、已由发送回调处理过的 ✗
     */
    fun startPolling() {
        if (pollJob?.isActive == true) return
        if (pollForbidden) return
        val account = MessageAccount.current() ?: return
        val peer = uid
        if (opened && openedAccount != account) return
        pollJob = viewModelScope.launch {
            while (isActive && account.isCurrent() && peer == uid) {
                val request = readRequest() ?: break
                val cursor = synchronized(items) {
                    items.lastOrNull {
                        !it.isPending &&
                            it.data.entityType == "message" &&
                            it.data.id.orEmpty().isNotBlank()
                    }?.data?.id.orEmpty().orEmpty()
                }
                if (cursor.isBlank()) {
                    // 还没有可比对的游标（列表空 / 对方一条都没发过）⇒ 等下一轮 ✓
                    delay(pollIntervalMs)
                    continue
                }
                val result = networkRepo.receiveMessage(cursor).first()
                if (!isCurrent(request)) continue
                val feed = result.getOrNull()
                if (feed == null) {
                    delay(pollBackoffMs)      // 网络错 / 异常 ⇒ 退避 ✓
                    continue
                }
                if (feed.status == -1) {
                    // 「你无法查看该私信」——会话不可读，再拉也没用 ✗
                    pollForbidden = true
                    break
                }
                if (!feed.message.isNullOrEmpty()) {
                    delay(pollBackoffMs)
                    continue
                }
                val known = synchronized(items) { items.map { it.key }.toHashSet() }
                val fresh = feed.data.orEmpty()
                    .filter { it.entityType == "message" }
                    .filter { it.id.orEmpty().isNotBlank() }
                    .filter { it.id.orEmpty() !in claimedIds }
                    .map { it.normalized() }
                    .filter { ChatItem(it).key !in known }
                if (fresh.isNotEmpty()) {
                    synchronized(items) { items.addAll(fresh.map { ChatItem(it) }) }
                    publish()
                }
                delay(pollIntervalMs)
            }
        }
    }

    /** 停止轮询（页面不可见时调用）。回到页面再 [startPolling] 就继续 ✓ */
    fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    override fun onCleared() {
        super.onCleared()
        stopPolling()
    }

    /** Only mark the successfully loaded, still-current conversation as read. */
    fun markRead() {
        val request = historyReady ?: return
        if (request.ukey.isBlank() || !isCurrent(request)) return
        if (readJob?.isActive == true) return
        readJob = viewModelScope.launch {
            if (!isCurrent(request)) return@launch
            networkRepo.readMessage(request.ukey).collect {
                if (!isCurrent(request)) return@collect
            }
        }
    }

    /**
     * 刚发出第一条消息时还没拿到 ukey，回会话列表里按对方 uid 认领。
     * 服务端建会话有延迟，列表可能还没刷出来，所以重试几次。
     */
    private suspend fun findUkeyByUid(): String {
        val request = readRequest() ?: return ""
        repeat(3) { attempt ->
            if (attempt > 0) delay(600)
            if (!isCurrent(request)) return ""
            val resolution = resolveConversation(request)
            if (!isCurrent(request)) return ""
            when (resolution) {
                is ConversationResolver.Resolution.Found -> return resolution.ukey
                is ConversationResolver.Resolution.Failure -> return ""
                ConversationResolver.Resolution.Missing -> Unit
            }
        }
        return ""
    }

}

/**
 * 把服务端下发的 [MessageResponse.Data] 归一化成「所有文本字段都非 null」。
 *
 * 为什么需要：模型里这些字段声明成非空 `String` ✗ 但 **Gson 反射填值不走构造器** ✓
 * 服务端没下发（或显式给 null）时，运行时就是 null ✗
 * 实测 `/v6/message/chat` 的 `messageEmpty` 条目 `id` / `message` 都是 null ✓
 * ⇒ 直接拿去渲染会 NPE（`CharSequence.length()` on null）✗
 */
private fun MessageResponse.Data.normalized(): MessageResponse.Data = copy(
    id = id.orEmpty(),
    entityType = entityType.orEmpty(),
    message = message.orEmpty(),
    fromuid = fromuid.orEmpty(),
    uid = uid.orEmpty(),
    title = title.orEmpty(),
    username = username.orEmpty(),
    fromusername = fromusername.orEmpty(),
    fromUserAvatar = fromUserAvatar.orEmpty(),
    userAvatar = userAvatar.orEmpty(),
    entityId = entityId?.takeIf { it.isNotBlank() },
    messagePic = messagePic?.takeIf { it.isNotBlank() }
)
