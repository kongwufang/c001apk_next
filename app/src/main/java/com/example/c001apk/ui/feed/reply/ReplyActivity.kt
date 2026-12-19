package com.example.c001apk.ui.feed.reply

import com.example.c001apk.util.AppLog
import com.example.c001apk.util.LogModule
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.CountDownTimer
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.View.OnTouchListener
import android.view.View.VISIBLE
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RatingBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.widget.ViewPager2
import com.bumptech.glide.Glide
import com.example.c001apk.BuildConfig
import com.example.c001apk.R
import com.example.c001apk.databinding.ActivityReplyBinding
import com.example.c001apk.databinding.ItemCaptchaBinding
import com.example.c001apk.logic.model.HomeFeedResponse
import com.example.c001apk.logic.model.OSSUploadPrepareModel
import com.example.c001apk.ui.base.BaseActivity
import com.example.c001apk.ui.publish.PublishDestination
import com.example.c001apk.ui.publish.PublishTarget
import com.example.c001apk.ui.publish.PublishTargetPicker
import com.example.c001apk.ui.publish.PublishTopics
import com.example.c001apk.ui.feed.reply.attopic.AtTopicActivity
import com.example.c001apk.ui.feed.reply.emoji.EmojiPanelBinder
import com.example.c001apk.util.emoji.EmojiPackStore
import com.example.c001apk.util.emoji.EmojiPackUpdater
import com.example.c001apk.util.ImageUtil.getImageDimensionsAndMD5
import com.example.c001apk.util.ImageUtil.showIMG
import com.example.c001apk.util.ImageUtil.toHex
import com.example.c001apk.util.TransitionAnim
import com.example.c001apk.util.dp
import com.example.c001apk.util.makeToast
import com.example.c001apk.util.ossUpload
import com.example.c001apk.view.EmojiTextWatcher
import com.example.c001apk.view.FastDeleteAtUserKeyListener
import com.example.c001apk.view.OnTextInputListener
import com.example.c001apk.view.SmoothInputLayout
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.elevation.SurfaceColors
import com.google.android.material.textfield.TextInputEditText
import com.google.gson.Gson
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID


/*
* Copyright (C) 2018 AlexMofer
*
* Licensed under the Apache License, Version 2.0 (the "License");
* you may not use this file except in compliance with the License.
* You may obtain a copy of the License at
*
*      http://www.apache.org/licenses/LICENSE-2.0
*
* Unless required by applicable law or agreed to in writing, software
* distributed under the License is distributed on an "AS IS" BASIS,
* WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
* See the License for the specific language governing permissions and
* limitations under the License.
*/ /**
 * 输入面板
 */

@AndroidEntryPoint
class ReplyActivity : BaseActivity<ActivityReplyBinding>(),
    View.OnClickListener, OnTouchListener, SmoothInputLayout.OnVisibilityChangeListener,
    SmoothInputLayout.OnKeyboardChangeListener {

    /** 回复页是半透明浮层（AppThemeTranslucent），底色由布局自己定，别盖页面底色 */
    override val pageBackground = false

    private val viewModel by viewModels<ReplyViewModel>()
    private val type: String? by lazy { intent.getStringExtra("type") }
    private val rid: String? by lazy { intent.getStringExtra("rid") }
    private val username: String? by lazy { intent.getStringExtra("username") }

    private val targetType: String? by lazy { intent.getStringExtra("targetType") }
    private val targetId: String? by lazy { intent.getStringExtra("targetId") }
    private val title: String? by lazy { intent.getStringExtra("title") }

    private val imm by lazy {
        getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    }
    private val color by lazy { SurfaceColors.SURFACE_1.getColor(this) }
    private var recentCodes: List<String> = emptyList()
    private lateinit var emojiBinder: EmojiPanelBinder
    private lateinit var pickMultipleMedia: ActivityResultLauncher<PickVisualMediaRequest>
    private var uriList: MutableList<Uri> = ArrayList()
    private var imageList = ArrayList<OSSUploadPrepareModel>()
    private var typeList = ArrayList<String>()
    private var md5List = ArrayList<ByteArray?>()
    private var dialog: AlertDialog? = null
    private lateinit var atTopicResultLauncher: ActivityResultLauncher<Intent>
    private var isFromAt = false
    private var restoringEditor = false
    private var pickingTopic = false
    private var checkingDestination = false
    private var destinationApproved = false
    private var targetPicker: PublishTargetPicker? = null
    private val photoEditorUid = com.example.c001apk.util.PrefManager.uid
    private val photoEditorGeneration = com.example.c001apk.util.PrefManager.messageAccountGeneration
    private var photoMode = com.example.c001apk.ui.publish.FeedPhotoMode.GRID
    private var photoModeSelector: com.example.c001apk.ui.publish.FeedPhotoModeSelector? = null

    private fun renderPhotoMode() {
        photoModeSelector?.render(targetPicker?.destination ?: PublishDestination())
        renderSelectedPhotos()
    }

    private fun renderSelectedPhotos() {
        binding.imageLayout.removeAllViews()
        val large = type != "createFeed" || resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE || com.example.c001apk.ui.publish.FeedPhotoMode.effective(
            photoMode, targetPicker?.destination ?: PublishDestination()) == com.example.c001apk.ui.publish.FeedPhotoMode.LARGE
        binding.imageLayout.orientation = if (large) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        binding.imageLayout.layoutParams = binding.imageLayout.layoutParams.apply {
            height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        }
        var row: LinearLayout? = null
        uriList.forEachIndexed { index, uri ->
            if (!large && index % 3 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                binding.imageLayout.addView(row)
            }
            val image = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(72.dp, 72.dp).apply { setMargins(4.dp, 4.dp, 4.dp, 4.dp) }
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = "移除第${index + 1}张图片"
                setOnClickListener {
                    val i = uriList.indexOf(uri)
                    if (i >= 0) { uriList.removeAt(i); typeList.removeAt(i); md5List.removeAt(i); imageList.removeAt(i) }
                    renderSelectedPhotos()
                }
            }
            Glide.with(this).load(uri).into(image)
            if (large) binding.imageLayout.addView(image) else row?.addView(image)
        }
        binding.imageLayout.isVisible = uriList.isNotEmpty()
    }

    @Suppress("DEPRECATION")
    private fun restorePhotoEditor(saved: Bundle?) {
        if (saved == null || saved.getString("photoEditorUid") != photoEditorUid ||
            saved.getLong("photoEditorGeneration", -1) != photoEditorGeneration) return
        photoMode = com.example.c001apk.ui.publish.FeedPhotoMode.normalize(saved.getInt("photoMode", 0))
        val uris = saved.getStringArrayList("photoUris") ?: return
        val names = saved.getStringArrayList("photoNames") ?: return
        val resolutions = saved.getStringArrayList("photoResolutions") ?: return
        val md5s = saved.getStringArrayList("photoMd5") ?: return
        val types = saved.getStringArrayList("photoTypes") ?: return
        if (listOf(names.size, resolutions.size, md5s.size, types.size).any { it != uris.size } || uris.size > 9) return
        uris.forEachIndexed { i, value ->
            val uri = Uri.parse(value)
            if (runCatching { contentResolver.openInputStream(uri)?.use { true } == true }.getOrDefault(false)) {
                uriList.add(uri); typeList.add(types[i]); imageList.add(OSSUploadPrepareModel(names[i], resolutions[i], md5s[i]))
                md5List.add(md5s[i].takeIf { it.matches(Regex("[0-9a-fA-F]{32}")) }?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray())
            }
        }
        renderSelectedPhotos()
    }

    // 发表点评（type=rating）：product/detail 下发的评分子项
    private val ratingItems by lazy {
        intent.getStringExtra("ratingItems")?.let {
            runCatching {
                Gson().fromJson(it, Array<HomeFeedResponse.RatingItem>::class.java).toList()
            }.getOrNull()
        }
    }
    private val subRatingBars = ArrayList<RatingBar>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        restoringEditor = savedInstanceState != null
        pickingTopic = savedInstanceState?.getBoolean("pickingTopic") ?: false
        isFromAt = savedInstanceState?.getBoolean("isFromAt") ?: false
        viewModel.type = type
        viewModel.rid = rid

        initView()
        initEditText()
        initPage()
        initEmojiPanel()
        initObserve()
        initPhotoPick()
        restorePhotoEditor(savedInstanceState)
        initAtUser()
        if (type == "createFeed") {
            val seed = if (targetType in listOf("tag", "product_phone", "apk") && !targetId.isNullOrBlank())
                PublishDestination(PublishTarget(targetType!!, targetId!!, title ?: intent.getStringExtra("targetTitle") ?: targetId!!))
                else PublishDestination()
            binding.publishTargetRow.isVisible = true
            targetPicker = PublishTargetPicker(this, binding.publishTargetRow, seed, savedInstanceState) { renderPhotoMode() }
            photoModeSelector = com.example.c001apk.ui.publish.FeedPhotoModeSelector(this, photoMode) {
                photoMode = it
                renderPhotoMode()
            }.also { binding.publishTargetRow.addView(it, 0) }
            renderPhotoMode()
        }

    }

    private fun initAtUser() {
        atTopicResultLauncher =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult())
            { result: ActivityResult ->
                if (result.resultCode == RESULT_OK) {
                    val value = result.data?.getStringExtra("data") ?: return@registerForActivityResult
                    if (pickingTopic) {
                        runCatching {
                            val edit = binding.editText
                            val start = edit.selectionStart.coerceIn(0, edit.length())
                            val end = edit.selectionEnd.coerceIn(start, edit.length())
                            val (updated, cursor) = PublishTopics.insertText(edit.text.toString(),
                                start, end, value.trim().trim('#'))
                            edit.editableText.replace(start, end, updated.substring(start, cursor))
                            edit.setSelection(cursor)
                        }.onFailure { makeToast(it.message ?: "无法添加话题") }
                    } else if (isFromAt) {
                        isFromAt = false
                        val end = binding.editText.selectionStart.coerceAtLeast(1)
                        binding.editText.editableText.replace(end - 1, end, value)
                    } else {
                        val edit = binding.editText
                        val start = edit.selectionStart.coerceIn(0, edit.length())
                        val end = edit.selectionEnd.coerceIn(start, edit.length())
                        edit.editableText.replace(start, end, value)
                    }
                }
            }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        targetPicker?.saveState(outState)
        outState.putString("photoEditorUid", photoEditorUid)
        outState.putLong("photoEditorGeneration", photoEditorGeneration)
        outState.putInt("photoMode", photoMode)
        outState.putStringArrayList("photoUris", ArrayList(uriList.map { it.toString() }))
        outState.putStringArrayList("photoNames", ArrayList(imageList.map { it.name }))
        outState.putStringArrayList("photoResolutions", ArrayList(imageList.map { it.resolution }))
        outState.putStringArrayList("photoMd5", ArrayList(imageList.map { it.md5 }))
        outState.putStringArrayList("photoTypes", ArrayList(typeList))
        outState.putBoolean("pickingTopic", pickingTopic)
        outState.putBoolean("isFromAt", isFromAt)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch(Dispatchers.Main) {
            delay(150)
            showInput()
        }
    }

    private fun initPhotoPick() {
        pickMultipleMedia =
            registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(9)) { uris ->
                if (uris.isNotEmpty()) {
                    runCatching {
                        uris.forEach { uri ->
                            if (uriList.size == 9) {
                                Toast.makeText(this, "最多选择9张图片", Toast.LENGTH_SHORT).show()
                                return@registerForActivityResult
                            }

                            val result = getImageDimensionsAndMD5(contentResolver, uri)
                            val md5Byte = result.second
                            val md5 = md5Byte?.toHex() ?: ""
                            val width = result.first?.first ?: 0
                            val height = result.first?.second ?: 0
                            val type = result.first?.third ?: ""

                            typeList.add(type)
                            md5List.add(md5Byte)
                            imageList.add(
                                OSSUploadPrepareModel(
                                    name = "${
                                        UUID.randomUUID().toString().replace("-", "")
                                    }.${if (type.startsWith("image/")) type.substring(6) else type}",
                                    resolution = "${width}x${height}",
                                    md5 = md5,
                                )
                            )
                            uriList.add(uri)

                            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                            renderSelectedPhotos()
                        }
                    }.onFailure {
                        MaterialAlertDialogBuilder(this)
                            .setTitle("获取图片信息失败")
                            .setMessage(it.message)
                            .setPositiveButton(android.R.string.ok, null)
                            .setNegativeButton("Log") { _, _ ->
                                MaterialAlertDialogBuilder(this)
                                    .setTitle("Log")
                                    .setMessage(it.stackTraceToString())
                                    .setPositiveButton(android.R.string.ok, null)
                                    .show()
                            }
                            .show()
                    }
                }
                binding.imageLayout.isVisible = uriList.isNotEmpty()
            }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun initView() {
        binding.emojiBtn?.setOnClickListener(this)
        binding.imageBtn.setOnClickListener(this)
        binding.atBtn.setOnClickListener(this)
        binding.tagBtn.setOnClickListener(this)
        binding.appBtn.setOnClickListener(this)
        binding.urlBtn.isVisible = false //type == "createFeed"
        if (type == "createFeed") {
            binding.urlBtn.setOnClickListener(this)
            binding.extraUrlLayout.setOnClickListener(this)
        }
        binding.keyboardBtn?.setOnClickListener(this)
        binding.checkBox.setOnClickListener(this)
        binding.publish.setOnClickListener(this)
        binding.editText.setOnTouchListener(this)
        binding.out.setOnTouchListener(this)
        (binding.main as? SmoothInputLayout)?.setOnVisibilityChangeListener(this)
        (binding.main as? SmoothInputLayout)?.setOnKeyboardChangeListener(this)
        val sheetRadius = resources.getDimension(R.dimen.ui_corner_extra_large)
        val radius = listOf(sheetRadius, sheetRadius, 0f, 0f)
        val radiusBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(this@ReplyActivity.color)
            cornerRadii = floatArrayOf(
                radius[0], radius[0],
                radius[1], radius[1],
                radius[2], radius[2],
                radius[3], radius[3]
            )
        }
        if (binding.main is SmoothInputLayout) {
            binding.inputLayout.background = radiusBg
            binding.emojiLayout.setBackgroundColor(color)
        } else
            binding.bottomLayout?.background = radiusBg
    }

    private fun initObserve() {
        viewModel.loadShareUrl.observe(this) { event ->
            event.getContentIfNotHandledOrReturnNull()?.let {
                closeDialog()

                viewModel.replyAndFeedData["extra_title"] = it.title
                viewModel.replyAndFeedData["extra_url"] = it.url

                binding.extraUrlLayout.isVisible = true
                binding.extraTitle.text = it.title
                binding.extraUrl.text = it.url
                if (it.logo.isNullOrEmpty()) {
                    binding.extraPic.apply {
                        setBackgroundColor(
                            MaterialColors.getColor(
                                this,
                                androidx.appcompat.R.attr.colorPrimary,
                                0
                            )
                        )
                        val link = getDrawable(R.drawable.ic_link)
                        link?.setTint(
                            MaterialColors.getColor(
                                this,
                                com.google.android.material.R.attr.colorOnPrimary,
                                0
                            )
                        )
                        Glide.with(this).load(link).into(this)
                    }
                } else {
                    binding.extraPic.apply {
                        setBackgroundColor(Color.TRANSPARENT)
                        showIMG(this, it.logo)
                    }
                }
            }
        }

        viewModel.uploadImage.observe(this) { event ->
            event.getContentIfNotHandledOrReturnNull()?.let { responseData ->
                viewModel.replyAndFeedData["pic"] =
                    responseData.fileInfo.joinToString(separator = ",") {
                        responseData.uploadPrepareInfo.uploadImagePrefix + "/" + it.uploadFileName
                    }
                lifecycleScope.launch(Dispatchers.IO) {
                    ossUpload(
                        this@ReplyActivity, responseData, uriList, typeList, md5List,
                        iOnSuccess = { index ->
                            AppLog.i(LogModule.FEED, "ReplyActivity", "uploadSuccess")
                            if (index == uriList.lastIndex) {
                                if (type == "createFeed" || type == "rating")
                                    viewModel.onPostCreateFeed()
                                else
                                    viewModel.onPostReply()
                            }
                        },
                        iOnFailure = {
                            AppLog.i(LogModule.FEED, "ReplyActivity", "uploadFailed")
                            runOnUiThread {
                                closeDialog()
                                Toast.makeText(this@ReplyActivity, "图片上传失败", Toast.LENGTH_SHORT)
                                    .show()
                            }
                        },
                        closeDialog = {
                            closeDialog()
                        }
                    )
                }
            }
        }

        viewModel.recentEmojiLiveData.observe(this) {
            if (binding.emojiPanel.currentItem == 0 && recentCodes.isNotEmpty()) return@observe
            recentCodes = it.orEmpty().map { entry -> entry.data }
            if (recentCodes.isEmpty() && viewModel.isInit) {
                viewModel.isInit = false
                binding.emojiPanel.setCurrentItem(1, false)
            }
            emojiBinder.updateRecent(recentCodes)
        }

        viewModel.over.observe(this) { event ->
            event.getContentIfNotHandledOrReturnNull()?.let {
                closeDialog()
                val intent = Intent()
                if (type == "createFeed" || type == "rating") {
                    Toast.makeText(this, "发布成功", Toast.LENGTH_SHORT).show()
                } else {
                    intent.putExtra("response_data", viewModel.responseData)
                }
                setResult(RESULT_OK, intent)
                finish()
            }
        }

        viewModel.toastText.observe(this) { event ->
            event.getContentIfNotHandledOrReturnNull()?.let {
                closeDialog()
                Toast.makeText(this, it, Toast.LENGTH_SHORT).show()
            }
        }

        viewModel.createDialog.observe(this) { event ->
            event?.getContentIfNotHandledOrReturnNull()?.let {
                closeDialog()

                val binding = ItemCaptchaBinding.inflate(
                    LayoutInflater.from(this), null, false
                )
                binding.captchaImg.setImageBitmap(it)
                binding.captchaText.highlightColor = ColorUtils.setAlphaComponent(
                    MaterialColors.getColor(
                        this,
                        androidx.appcompat.R.attr.colorPrimaryDark,
                        0
                    ), 128
                )
                MaterialAlertDialogBuilder(this).apply {
                    setView(binding.root)
                    setTitle("captcha")
                    setNegativeButton(android.R.string.cancel, null)
                    setPositiveButton("验证并继续") { _, _ ->
                        viewModel.requestValidateData = HashMap()
                        viewModel.requestValidateData["type"] = "err_request_captcha"
                        viewModel.requestValidateData["code"] = binding.captchaText.text.toString()
                        viewModel.requestValidateData["mobile"] = ""
                        viewModel.requestValidateData["idcard"] = ""
                        viewModel.requestValidateData["name"] = ""
                        viewModel.onPostRequestValidate()
                    }
                }.create().apply {
                    window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
                    binding.captchaText.requestFocus()
                }.show()
            }
        }

    }

    private fun closeDialog() {
        dialog?.dismiss()
        dialog = null
    }

    private fun initPage() {
        binding.checkBox.text = if (type == "createFeed") "仅自己可见"
        else "回复并转发"
        binding.title.text = when (type) {
            "createFeed" -> "发布动态"
            "createArticle" -> "发布图文"
            else -> "回复"
        }
        if (type != "createFeed" && !username.isNullOrEmpty())
            binding.editText.hint = "回复: $username"
        binding.publish.isClickable = false
        if (!restoringEditor) title?.let {
            binding.editText.editableText.append("#${it}# ")
        }
        if (type == "rating") {
            // 机型点评：评分面板占住主区域，输入框只写正文
            binding.title.text = "发表点评"
            binding.ratingTarget.text = intent.getStringExtra("ratingTarget").orEmpty()
            binding.checkBox.isVisible = false
            binding.out.layoutParams =
                (binding.out.layoutParams as LinearLayout.LayoutParams).apply {
                    height = 30.dp
                    weight = 0f
                }
            binding.ratingLayout.isVisible = true
            // 总体分恒为 5 星：rating_score_1 云端只收 1~5（实测 6 及以上回「请正确打分」），
            // 而 layout / layout-land 是两份文件、容易只改一份（曾出现横屏还是 10 星），
            // 这里再兜一次，保证任何屏幕方向下总体分都是 5 星。
            binding.ratingOverall.numStars = 5
            binding.ratingOverall.stepSize = 1f
            initRatingItems()
            // 面板底色：Activity 是半透明主题（AppThemeTranslucent），
            // 评分面板不铺底色的话下层页面会直接透上来，评分项/输入框糊成一片
            val sheetColor = color
            binding.ratingLayout.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(sheetColor)
                cornerRadii = floatArrayOf(
                    resources.getDimension(R.dimen.ui_corner_extra_large), resources.getDimension(R.dimen.ui_corner_extra_large),
                    resources.getDimension(R.dimen.ui_corner_extra_large), resources.getDimension(R.dimen.ui_corner_extra_large),
                    0f, 0f,
                    0f, 0f
                )
            }
            // 输入面板与评分面板同色，去掉上面两个圆角，避免接缝处露出断层
            binding.inputLayout.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(sheetColor)
            }
        }
    }

    private fun initRatingItems() {
        binding.ratingItems.removeAllViews()
        subRatingBars.clear()
        ratingItems?.forEach { item ->
            val row = LinearLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                orientation = LinearLayout.VERTICAL
            }
            row.addView(
                TextView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    textSize = 14f
                    text = item.name
                }
            )
            val bar = RatingBar(this, null, android.R.attr.ratingBarStyleSmall).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                // ratingBarStyleSmall（Widget.RatingBar.Small）的框架样式把 isIndicator 写死为 true，
                // 那时 ProgressBar.onTouchEvent 直接 return false → 星星点不动，必须显式关掉；
                // 再靠 padding 把只有 14dip 高的点击区撑到 ~34dp。
                // 只能用 setIsIndicator()：框架的 getter 是 isIndicator()、setter 是 setIsIndicator()，
                // Kotlin 合不成可写属性，写 `isIndicator = false` 会报 Val cannot be reassigned
                setIsIndicator(false)
                numStars = 5
                stepSize = 1f
                setPadding(0, 10.dp, 0, 10.dp)
            }
            val desc = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                textSize = 12f
                setTextColor(getColor(android.R.color.darker_gray))
            }
            bar.setOnRatingBarChangeListener { _, rating, fromUser ->
                if (fromUser)
                    desc.text = item.starDesc
                        ?.getOrNull(rating.toInt() - 1)
                        ?.let { "${item.name}：$it" }
                        .orEmpty()
            }
            row.addView(bar)
            row.addView(desc)
            subRatingBars.add(bar)
            binding.ratingItems.addView(row)
        }
    }

    private fun initEmojiPanel() {
        emojiBinder = EmojiPanelBinder(
            this,
            binding.emojiPanel,
            binding.indicator,
            onClickEmoji = {
                with(binding.editText) {
                    if (it == "[c001apk]") {
                        onBackSpace()
                    } else {
                        editableText.replace(selectionStart, selectionEnd, it)
                        viewModel.updateRecentEmoji(it)
                    }
                }
            },
            onCountStart = {
                countDownTimer.start()
            },
            onCountStop = {
                countDownTimer.cancel()
            },
            onClearRecent = {
                viewModel.deleteAll()
            },
        )
        emojiBinder.bind()
        // The pack may arrive after this screen opens (first download or background update).
        lifecycleScope.launch {
            EmojiPackStore.state.collect { emojiBinder.refresh() }
        }
        lifecycleScope.launch {
            EmojiPackUpdater.state.collect { emojiBinder.updateDownloadState(it) }
        }
    }

    private val countDownTimer: CountDownTimer = object : CountDownTimer(100000, 50) {
        override fun onTick(millisUntilFinished: Long) {
            onBackSpace()
        }

        override fun onFinish() {}
    }

    private fun onBackSpace() {
        dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
        ViewCompat.performHapticFeedback(binding.editText, HapticFeedbackConstantsCompat.CONFIRM)
    }

    private fun initEditText() {
        binding.editText.apply {
            highlightColor = ColorUtils.setAlphaComponent(
                MaterialColors.getColor(
                    this@ReplyActivity,
                    androidx.appcompat.R.attr.colorPrimaryDark,
                    0
                ), 128
            )
            addTextChangedListener(EmojiTextWatcher(this@ReplyActivity, binding.editText.textSize) {
                if (binding.editText.text.toString().trim().isBlank()) {
                    binding.publish.isClickable = false
                    binding.publish.setTextColor(getColor(android.R.color.darker_gray))
                } else {
                    binding.publish.isClickable = true
                    binding.publish.setTextColor(
                        MaterialColors.getColor(
                            this@ReplyActivity,
                            androidx.appcompat.R.attr.colorPrimary,
                            0
                        )
                    )
                }
            })
            addTextChangedListener(OnTextInputListener("@") {
                isFromAt = true
                launchAtTopic("user")
            })
            setOnKeyListener(FastDeleteAtUserKeyListener())
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        closeDialog()
        countDownTimer.cancel()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        window.navigationBarColor = SurfaceColors.SURFACE_1.getColor(this)
    }

    private fun showInput() {
        if (binding.main is SmoothInputLayout)
            (binding.main as? SmoothInputLayout)?.showKeyboard()
        else
            binding.editText.let {
                it.requestFocus()
                it.requestFocusFromTouch()
                imm.showSoftInput(it, InputMethodManager.SHOW_IMPLICIT)
            }
    }

    private fun showEmoji() {
        if (EmojiPackStore.version() == 0) EmojiPackUpdater.ensureAvailable()
        (binding.main as? SmoothInputLayout)?.showEmojiPanel(true)
    }

    @SuppressLint("InflateParams")
    override fun onClick(view: View) {
        when (view.id) {
            R.id.extraUrlLayout -> {
                binding.extraUrlLayout.isVisible = false
                viewModel.replyAndFeedData["extra_title"] = ""
                viewModel.replyAndFeedData["extra_url"] = ""
            }

            R.id.urlBtn -> {
                ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.CONFIRM)
                val urlView = LayoutInflater.from(this@ReplyActivity)
                    .inflate(R.layout.item_edittext, null, false)
                val editText: TextInputEditText = urlView.findViewById(R.id.editText)
                editText.highlightColor = ColorUtils.setAlphaComponent(
                    MaterialColors.getColor(
                        this,
                        androidx.appcompat.R.attr.colorPrimaryDark,
                        0
                    ), 128
                )
                MaterialAlertDialogBuilder(this).apply {
                    setTitle("添加网络链接")
                    setView(urlView)
                    setPositiveButton(android.R.string.ok) { _, _ ->
                        viewModel.loadShareUrl(editText.text.toString())
                        showDialog()
                    }
                    setNegativeButton(android.R.string.cancel, null)
                }.create().apply {
                    window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
                    editText.requestFocus()
                }.show()
            }

            R.id.atBtn -> {
                ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.CONFIRM)
                launchAtTopic("user")
            }

            R.id.tagBtn -> {
                ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.CONFIRM)
                launchAtTopic("topic")
            }

            R.id.appBtn -> {
                ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.CONFIRM)

            }

            R.id.imageBtn -> {
                ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.CONFIRM)
                launchPick()
            }

            R.id.keyboardBtn -> {
                ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.CONFIRM)
                with(binding.main as? SmoothInputLayout) {
                    if (binding.emojiLayout.isVisible) {
                        this?.closeEmojiPanel()
                    } else if (this?.isKeyBoardOpen == true) {
                        closeKeyboard(false)
                    } else {
                        showInput()
                    }
                }
            }

            R.id.emojiBtn -> {
                ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.CONFIRM)
                if (binding.emojiBtn?.isSelected == true) {
                    showInput()
                } else {
                    showEmoji()
                }
            }

            R.id.checkBox ->
                ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.CONFIRM)

            R.id.publish -> {
                if (photoEditorUid != com.example.c001apk.util.PrefManager.uid ||
                    photoEditorGeneration != com.example.c001apk.util.PrefManager.messageAccountGeneration) {
                    makeToast("账号已切换，请重新打开发布页")
                    return
                }
                if (type == "createFeed" && !destinationApproved) {
                    if (checkingDestination) return
                    checkingDestination = true
                    lifecycleScope.launch {
                        try {
                            if (targetPicker?.validateForPublish() != false) {
                                destinationApproved = true
                                try { onClick(binding.publish) } finally { destinationApproved = false }
                            }
                        } finally { checkingDestination = false }
                    }
                    return
                }
                if (type == "createFeed") {
                    viewModel.replyAndFeedData["id"] = ""
                    viewModel.replyAndFeedData["message"] = binding.editText.text.toString()
                    viewModel.replyAndFeedData["type"] = "feed"
                    // 酷安 16.2.2 起「仅自己可见」改为 publish_status：1=仅自己可见，0=公开。
                    // 旧的 status=-1 已被服务端废弃（返回 -116 请升级新版本酷安）。
                    viewModel.replyAndFeedData["status"] = "1"
                    viewModel.replyAndFeedData["publish_status"] =
                        if (binding.checkBox.isChecked) "1" else "0"

                    val destination = targetPicker?.destination ?: PublishDestination()
                    destination.applyTo(viewModel.replyAndFeedData)
                    com.example.c001apk.ui.publish.FeedPhotoMode.applyTo(viewModel.replyAndFeedData, photoMode, destination)

                    if (uriList.isNotEmpty()) {
                        viewModel.onPostOSSUploadPrepare(imageList)
                    } else {
                        viewModel.onPostCreateFeed()
                    }
                } else if (type == "rating") {
                    // 机型点评（2026-10-05 接口实测结论）：
                    //   rating_score_1 是 1~5 星，原值提交；实测 6 及以上一律回「请正确打分」，
                    //   所以总体分只能用 5 星控件（activity_reply.xml 里 numStars=5）。
                    //   v4_score_item_1..n 才是 0~10 量纲，每星 2 分（真机提交 10/8/6/4/2），
                    //   且 6 个子项必须全部 >0，漏一个或传 0 会回「-48 子项xx没有评分」。
                    val overallScore = binding.ratingOverall.rating.toInt()
                    val itemScores = subRatingBars.map { it.rating.toInt() * 2 }
                    if (overallScore <= 0 || itemScores.any { it <= 0 }) {
                        Toast.makeText(this, "请给总体评分和每个分项都打分", Toast.LENGTH_SHORT).show()
                        return
                    }
                    viewModel.replyAndFeedData.apply {
                        put("id", "")
                        put("message", binding.editText.text.toString())
                        put("type", "rating")
                        put("status", "1")
                        put("publish_status", "0")
                        targetType?.let { put("targetType", it) }
                        targetId?.let { put("targetId", it) }
                        put("rating_score_1", overallScore.toString())
                        itemScores.forEachIndexed { index, score ->
                            put("v4_score_item_${index + 1}", score.toString())
                        }
                        put("comment_good", binding.goodText.text.toString())
                        put("comment_general", "")
                        put("comment_bad", binding.badText.text.toString())
                        put("buy_status", if (binding.buyStatus.isChecked) "1" else "0")
                    }
                    if (uriList.isNotEmpty()) {
                        viewModel.onPostOSSUploadPrepare(imageList)
                    } else {
                        viewModel.onPostCreateFeed()
                    }
                } else {
                    viewModel.replyAndFeedData["message"] = binding.editText.text.toString()
                    viewModel.replyAndFeedData["replyAndForward"] =
                        if (binding.checkBox.isChecked) "1" else "0"
                    if (uriList.isNotEmpty()) {
                        viewModel.onPostOSSUploadPrepare(imageList)
                    } else {
                        viewModel.onPostReply()
                    }
                }
                showDialog()
            }

        }
    }

    @SuppressLint("InflateParams")
    private fun showDialog() {
        dialog = MaterialAlertDialogBuilder(
            this,
            R.style.ThemeOverlay_MaterialAlertDialog_Rounded
        ).apply {
            setView(
                LayoutInflater.from(this@ReplyActivity)
                    .inflate(R.layout.dialog_refresh, null, false)
            )
            setCancelable(false)
        }.create()
        dialog?.show()
        val decorView: View? = dialog?.window?.decorView
        val paddingTop: Int = decorView?.paddingTop ?: 0
        val paddingBottom: Int = decorView?.paddingBottom ?: 0
        val paddingLeft: Int = decorView?.paddingLeft ?: 0
        val paddingRight: Int = decorView?.paddingRight ?: 0
        val width = 80.dp + paddingLeft + paddingRight
        val height = 80.dp + paddingTop + paddingBottom
        dialog?.window?.setLayout(width, height)
    }

    private fun launchAtTopic(type: String) {
        pickingTopic = type == "topic"
        val intent = Intent(this, AtTopicActivity::class.java)
        intent.putExtra("type", type)
        val options = TransitionAnim.enterOptionsCompat(this)
        atTopicResultLauncher.launch(intent, options)
    }

    private fun launchPick() {
        (binding.main as? SmoothInputLayout)?.closeKeyboard(false)
        val options = TransitionAnim.photoPickerOptions(this)
        try {
            pickMultipleMedia.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                options
            )
        } catch (e: ActivityNotFoundException) {
            makeToast("Activity Not Found")
            e.printStackTrace()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(view: View, motionEvent: MotionEvent): Boolean {
        when (view.id) {
            R.id.out -> {
                finish()
            }
        }
        return false
    }

    override fun onVisibilityChange(visibility: Int) { // 0->visible, 8->gone
        binding.emojiBtn?.isSelected = visibility == VISIBLE
        binding.emojiBtn?.setImageResource(
            if (visibility == VISIBLE) R.drawable.ic_keyboard
            else R.drawable.ic_emoji
        )
        if (binding.emojiBtn?.isSelected == true)
            binding.keyboardBtn?.setImageResource(R.drawable.outline_keyboard_hide_24)
        if (binding.emojiBtn?.isSelected == false && (binding.main as? SmoothInputLayout)?.isKeyBoardOpen == false)
            binding.keyboardBtn?.setImageResource(R.drawable.outline_keyboard_show_24)
    }

    override fun onKeyboardChanged(open: Boolean) {
        binding.keyboardBtn?.setImageResource(
            if (open || binding.emojiBtn?.isSelected == true) R.drawable.outline_keyboard_hide_24
            else R.drawable.outline_keyboard_show_24
        )
    }

    override val usesSheetTransition: Boolean get() = true

}