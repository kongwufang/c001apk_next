package com.example.c001apk.ui.message

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.example.c001apk.R
import com.example.c001apk.adapter.HeaderAdapter
import com.example.c001apk.adapter.LoadingState
import com.example.c001apk.databinding.FragmentMineBinding
import com.example.c001apk.ui.account.AccountManagerActivity
import com.example.c001apk.ui.base.BaseFragment
import com.example.c001apk.ui.login.WebLoginActivity
import com.example.c001apk.ui.main.MainActivity
import com.example.c001apk.ui.settings.SettingsActivity
import com.example.c001apk.ui.user.UserActivity
import com.example.c001apk.util.AccountVault
import com.example.c001apk.util.ImageUtil
import com.example.c001apk.util.IntentUtil
import com.example.c001apk.util.NoticeRepo
import com.example.c001apk.util.PrefManager
import com.example.c001apk.util.SelfUpdates
import com.example.c001apk.util.UpdateChecker
import com.example.c001apk.util.UpdateState
import com.example.c001apk.util.VerifyBadge
import com.example.c001apk.util.dp
import com.example.c001apk.view.LinearItemDecoration
import com.example.c001apk.view.MessStaggerItemDecoration
import com.google.android.material.color.MaterialColors
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.net.URLDecoder

/**
 * 「我的」页（2026-10-05 按桌面版重排）：头部用户卡 + 动态/关注/粉丝统计卡 + 功能宫格。
 *
 * 通知列表和消息入口已经搬去 MessageCenterActivity，这里只剩个人中心本身，
 * 页面结构因此简化成三段静态卡片，不再有分页和 Footer。
 */
@AndroidEntryPoint
class MineFragment : BaseFragment<FragmentMineBinding>() {

    private val viewModel by viewModels<MineViewModel>()
    private val messageFirstAdapter by lazy { MessageFirstAdapter() }
    private val mineMenuAdapter by lazy { MineMenuAdapter() }

    // Only the update moves above the statistics; notices keep their original bottom slot.
    private val updateCardAdapter by lazy { createSideCardAdapter(includeUpdate = true) }
    private val sideCardAdapter by lazy { createSideCardAdapter(includeUpdate = false) }

    private fun createSideCardAdapter(includeUpdate: Boolean) =
        SideCardAdapter(
            onOpenUrl = { url ->
                UpdateChecker.openExternal(
                    requireContext(), url, getString(R.string.update_open_link_failed)
                )
            },
            onDownload = { info -> UpdateChecker.openDownload(requireContext(), info) },
            onSkipVersion = { versionCode -> SelfUpdates.skip(versionCode) },
            onInstall = { versionCode -> SelfUpdates.install(requireActivity(), versionCode) },
            onNoticeDismissed = { /* PrefManager 已写 ✓ 这里不用做事 */ },
            includeUpdate = includeUpdate,
            includeNotices = !includeUpdate,
        )
    private lateinit var mLayoutManager: LinearLayoutManager
    private lateinit var sLayoutManager: StaggeredGridLayoutManager
    private val isPortrait by lazy {
        resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
    }
    private val isLogin by lazy { PrefManager.isLogin }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        if (!viewModel.isInit) {
            initView()
            initLogin()
            initScroll()
            initRefresh()
        }
        // ★ 2026-11-07 修：观察者**必须每次建视图都注册** ✗ 不能塞进上面那个 if
        //   原因：`isInit` 默认 true、第一次 onResume 才置 false
        //   ⇒ 之后视图重建（切 tab / 返回）时 observers 早跟着旧 viewLifecycleOwner 死了
        //   ⇒ 再也不会注册 ⇒ 心跳推送的卡只能重启 App 才看到 ✗（用户实测踩到）
        initObserve()
        // 每次进侧栏都拉一次 ✓ 公告是时效性的 ✓ 服务端 60 秒缓存兜底 ✓
        viewModel.fetchNotices()
    }

    private fun initView() {
        binding.recyclerView.apply {
            adapter = sidebarContentAdapter(
                HeaderAdapter(),
                updateCardAdapter,
                messageFirstAdapter,
                mineMenuAdapter,
                sideCardAdapter
            )
            layoutManager =
                if (isPortrait) {
                    mLayoutManager = LinearLayoutManager(requireContext())
                    mLayoutManager
                } else {
                    sLayoutManager =
                        StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL)
                    sLayoutManager
                }
            if (isPortrait)
                addItemDecoration(LinearItemDecoration(10.dp))
            else
                addItemDecoration(MessStaggerItemDecoration(10.dp))
        }
    }

    private fun initLogin() {
        binding.isLogin = isLogin
        messageFirstAdapter.setMode(isLogin, PrefManager.saveFollowToCloud)
        // 工具栏（含设置图标）不管登没登录都要显示，只有「退出登录」跟着登录状态走
        initMenu()
        if (isLogin) {
            // 头部整块（头像 + 昵称 + 等级 + 进度）点击进入自己的主页
            binding.profileLayout.setOnClickListener {
                if (PrefManager.uid.isNotEmpty())
                    IntentUtil.startActivity<UserActivity>(requireContext()) {
                        putExtra("id", PrefManager.uid)
                    }
            }
            if (viewModel.initLogin) {
                viewModel.initLogin = false
                showProfile()
                getData()
            }
        } else {
            binding.clickToLogin.setOnClickListener {
                if (AccountVault.accounts().isNotEmpty()) {
                    IntentUtil.startActivity<AccountManagerActivity>(requireContext()) {}
                } else {
                    IntentUtil.startActivity<WebLoginActivity>(requireContext()) {}
                }
            }
        }
    }

    private fun initObserve() {
        viewModel.localFollowCount.observe(viewLifecycleOwner, messageFirstAdapter::setLocalFollowCount)
        viewModel.countList.observe(viewLifecycleOwner) {
            messageFirstAdapter.setFFFList(it)
        }

        viewModel.notices.observe(viewLifecycleOwner) { sideCardAdapter.setNotices(it) }
        NoticeRepo.heartbeatRefresh.observe(viewLifecycleOwner) { viewModel.notices.value = it }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                SelfUpdates.state.collect { state ->
                    // A manual About check may find a release even when automatic checks are off.
                    updateCardAdapter.setUpdate(if (PrefManager.isCheckUpdateStable) state else UpdateState.Idle)
                }
            }
        }

        // ★ 2026-11-07：心跳**直接推**了一张公告卡 ⇒ 侧栏活着就立刻刷出来 ✓
        //   不用等用户「退出再进我的」✓ 卡本身已经存本机 ✓ 这里只是提前刷新
        NoticeRepo.pushedSignal.observe(viewLifecycleOwner) {
            viewModel.fetchNotices()
        }

        viewModel.loadingState.observe(viewLifecycleOwner) {
            when (it) {
                is LoadingState.LoadingDone -> {
                    binding.swipeRefresh.isRefreshing = false
                    showProfile()
                }

                is LoadingState.LoadingFailed -> {
                    binding.swipeRefresh.isRefreshing = false
                }

                else -> {}
            }
        }
    }

    private fun initScroll() {
        binding.recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)
                if (dy > 0) {
                    (activity as? MainActivity)?.hideNavigationView()
                } else if (dy < 0) {
                    (activity as? MainActivity)?.showNavigationView()
                }
            }
        })
    }

    private fun initRefresh() {
        binding.swipeRefresh.apply {
            setColorSchemeColors(
                MaterialColors.getColor(
                    requireContext(),
                    androidx.appcompat.R.attr.colorPrimary,
                    0
                )
            )
            setOnRefreshListener {
                if (isLogin) {
                    binding.swipeRefresh.isRefreshing = true
                    getData()
                } else
                    binding.swipeRefresh.isRefreshing = false
            }
        }
    }

    private fun getData() {
        viewModel.fetchProfile()
    }

    override fun onResume() {
        super.onResume()
        messageFirstAdapter.setMode(PrefManager.isLogin, PrefManager.saveFollowToCloud)
        // 编辑资料（头像）返回后同步头部
        if (isLogin) showProfile()
        if (viewModel.isInit) {
            viewModel.isInit = false
            initView()
            initLogin()
            initScroll()
            initRefresh()
        }
        // ★ 2026-11-07：每次回到「我的」都刷一次侧栏卡片 ✓
        //   · 心跳推送的卡到了 ⇒ 切回来就能看到（不用重启 ✓）
        //   · 观察者已在 onViewCreated 里注册 ✓ 这里只管数据 ✓
        viewModel.fetchNotices()
    }

    private fun initMenu() {
        binding.toolBar.apply {
            // onResume 里也会走到这里，先清空避免菜单项被重复 inflate
            menu.clear()
            inflateMenu(R.menu.message_menu)
            // 未登录也能进设置，只是没有「退出登录」可按
            menu.findItem(R.id.logout)?.isVisible = isLogin
            setOnMenuItemClickListener {
                when (it.itemId) {
                    // 账号管理（图标已改成 ic_mine_selector）：
                    // 进账号管理页，退出登录按钮挪到那一页的最底下 ✗
                    R.id.logout -> {
                        IntentUtil.startActivity<AccountManagerActivity>(requireContext()) {}
                        true
                    }

                    R.id.settings -> {
                        IntentUtil.startActivity<SettingsActivity>(requireContext()) {}
                        true
                    }

                    else -> false
                }
            }
        }
    }

    @SuppressLint("SetTextI18n")
    private fun showProfile() {
        binding.name.text = URLDecoder.decode(PrefManager.username, "UTF-8")
        binding.level.text = "Lv.${PrefManager.level}"
        binding.exp.text = "${PrefManager.experience}/${PrefManager.nextLevelExperience}"
        binding.progress.max = PrefManager.nextLevelExperience.toIntOrNull() ?: -1
        binding.progress.progress = PrefManager.experience.toIntOrNull() ?: -1
        if (PrefManager.userAvatar.isNotEmpty())
            ImageUtil.showIMG(binding.avatar, PrefManager.userAvatar)
        // 自己的认证信息本地没存 status，只有维护者那条特例能认出来（uid 判定）
        VerifyBadge.applyTo(binding.verifyBadge, PrefManager.uid, null, null)
    }

}
