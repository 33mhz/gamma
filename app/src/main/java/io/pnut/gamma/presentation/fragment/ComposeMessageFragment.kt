package io.pnut.gamma.presentation.fragment

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.os.BundleCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.map
import java.io.File
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.AndroidEntryPoint
import io.pnut.gamma.R
import io.pnut.gamma.databinding.FragmentComposePostBinding
import io.pnut.gamma.data.db.dao.CacheDao
import io.pnut.gamma.domain.repository.IAccountRepository
import io.pnut.gamma.domain.repository.IPreferenceRepository
import io.pnut.gamma.presentation.adapter.UserSuggestionAdapter
import io.pnut.gamma.presentation.util.MentionViewModelDelegate
import io.pnut.gamma.presentation.adapter.ComposeThumbnailAdapter
import io.pnut.gamma.domain.entity.Channel
import io.pnut.gamma.domain.entity.Message
import io.pnut.gamma.domain.usecases.PostUseCase
import io.pnut.gamma.domain.usecases.GetChannelUseCase
import io.pnut.gamma.domain.entity.raw.Broadcast
import io.pnut.gamma.domain.entity.raw.ChannelInvite
import io.pnut.gamma.domain.model.io.PostInputData
import io.pnut.gamma.domain.entity.PostBody
import io.pnut.gamma.domain.entity.User
import io.pnut.gamma.domain.entity.raw.OEmbed
import io.pnut.gamma.domain.entity.raw.RawValue
import io.pnut.gamma.domain.model.Account
import io.pnut.gamma.domain.model.UriInfo
import io.pnut.gamma.domain.model.io.CreateMessageInputData
import io.pnut.gamma.broadcast.MessageReceiver
import io.pnut.gamma.domain.model.io.CreatePollInputData
import io.pnut.gamma.domain.model.io.UploadFileInputData
import io.pnut.gamma.domain.usecases.CreateMessageUseCase
import io.pnut.gamma.domain.usecases.GetAccountListUseCase
import io.pnut.gamma.domain.usecases.GetCurrentAccountUseCase
import io.pnut.gamma.domain.usecases.UploadFileUseCase
import io.pnut.gamma.presentation.activity.EditPhotoActivity
import io.pnut.gamma.presentation.util.AnimationCallback
import io.pnut.gamma.presentation.util.BackPressedHookable
import io.pnut.gamma.presentation.util.BindingUtil
import io.pnut.gamma.presentation.util.CameraDelegate
import io.pnut.gamma.presentation.util.DateUtil
import io.pnut.gamma.presentation.util.Util
import io.pnut.gamma.util.Constants
import io.pnut.gamma.util.ErrorCollections
import io.pnut.gamma.util.LogUtil
import io.pnut.gamma.util.SingleLiveEvent
import io.pnut.gamma.domain.entity.PollPostBody
import io.pnut.gamma.domain.entity.raw.PollNotice
import io.pnut.gamma.domain.entity.raw.Spoiler
import io.pnut.gamma.domain.entity.raw.replacement.PostPoll
import io.pnut.gamma.domain.usecases.CreatePollUseCase
import io.pnut.gamma.util.showAsError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.ArrayList
import javax.inject.Inject

@AndroidEntryPoint
class ComposeMessageFragment : BaseFragment(),
    AnimationCallback,
    BackPressedHookable, SpoilerDialogFragment.Callback,
    ChangeAccountDialogFragment.Callback, ComposePollFragment.Callback {

    private lateinit var suggestionAdapter: UserSuggestionAdapter

    override fun onDiscardPoll() {
        viewModel.enablePoll.value = false
        updatePollMenuItem()
    }

    override fun onUpdateSpoiler(spoiler: Spoiler?) {
        viewModel.spoiler = spoiler
        updateSpoilerMenuItem()
    }

    override fun changeAccount(account: Account) {
        viewModel.currentUserIdLiveData.value = account.id
    }

    override fun onAnimationEnd(open: Boolean) {
        if (open) {
            focusToEditText()
        }
    }

    override fun onBackPressed() {
        cancelToCompose()
    }

    override fun onAnimationStart(open: Boolean) {
        if (!open) {
            Util.hideKeyboard(binding.composeTextEditText)
        }
    }

    interface Callback {
        fun onFinish()
        fun addFragment(fragment: Fragment)
    }

    private enum class BundleKey {
        ChannelId, ReplyTarget, InitialText, InitialPhoto, ChannelTitle, Channel, ReplyAll
    }

    private enum class DialogKey {
        Discard, Spoiler, Accounts
    }

    private enum class RequestCode { Discard }

    private val enablePollObserver = Observer<Boolean> {
        updatePollMenuItem()
        togglePollView(it)
    }

    private val pollFragment: ComposePollFragment?
        get() = childFragmentManager.findFragmentById(R.id.pollLayout) as? ComposePollFragment

    private fun togglePollView(it: Boolean) {
        val ft = childFragmentManager.beginTransaction()
        if (it) {
            ft
                .setCustomAnimations(android.R.anim.fade_in, android.R.anim.fade_out)
                .replace(R.id.pollLayout, ComposePollFragment.newInstance())
        } else {
            pollFragment?.let { ft.remove(it) }
        }
        ft.commit()
    }

    private var listener: Callback? = null
    private val thumbnailAdapterListener = object : ComposeThumbnailAdapter.Callback {
        override fun updateList(list: List<UriInfo>) {
            viewModel.media = list.toMutableList()
        }

        override fun onClick(uri: Uri, index: Int) {
            val newIntent = EditPhotoActivity.newIntent(requireContext(), uri, index)
            editPhotoLauncher.launch(newIntent)
        }

        override fun onRemove() {
            if (adapter.getItems().isNotEmpty()) return
            viewModel.previewAttachmentsVisibility.value = View.GONE
        }
    }

    private val counterObserver = Observer<Int> {
        updateSendMenuItem()
        updateBroadcastMenuItem()
    }

    private fun updateSendMenuItem() {
        val menuItem = findMenuItemWithinRightMenu(R.id.menuPost) ?: return
        val count = viewModel.counter.value ?: 0
        val enabled = (0 <= count) && count < viewModel.maxLength
        menuItem.isEnabled = enabled
    }

    private fun updateBroadcastMenuItem() {
        val menuItem = findMenuItemWithinRightMenu(R.id.menuBroadcast) ?: return
        val canBroadcast = viewModel.canBroadcast.value == true
        val broadcastEnabled = viewModel.broadcastEnabled.value == true
        menuItem.isVisible = canBroadcast
        menuItem.isEnabled = broadcastEnabled
        menuItem.isChecked = viewModel.isBroadcastRequested.value == true
        Util.setTintForCheckableMenuItem(requireContext(), menuItem)
    }

    private fun findMenuItemWithinRightMenu(menuId: Int): MenuItem? {
        val menu = binding.viewRightActionMenuView.menu ?: return null
        return menu.findItem(menuId)
    }

    private fun findMenuItemWithinLeftMenu(menuId: Int): MenuItem? {
        val menu = binding.viewLeftActionMenuView.menu ?: return null
        return menu.findItem(menuId)
    }

    private fun updateNsfwMenuItem() {
        val nsfwMenuItem = findMenuItemWithinLeftMenu(R.id.menuNsfw) ?: return
        val nsfwFlag = viewModel.nsfw.value ?: false
        nsfwMenuItem.isChecked = nsfwFlag
        Util.setTintForCheckableMenuItem(requireContext(), nsfwMenuItem)
    }

    private fun updatePollMenuItem() {
        val pollMenuItem = findMenuItemWithinLeftMenu(R.id.menuPoll) ?: return
        pollMenuItem.isChecked = viewModel.enablePoll.value == true
        Util.setTintForCheckableMenuItem(requireContext(), pollMenuItem)
    }

    private fun updateSpoilerMenuItem() {
        val spoilerMenuItem = findMenuItemWithinLeftMenu(R.id.menuSpoiler) ?: return
        spoilerMenuItem.isChecked = viewModel.spoiler != null
        Util.setTintForCheckableMenuItem(requireContext(), spoilerMenuItem)
    }

    private fun syncMenuState() {
        updateSendMenuItem()
        updateNsfwMenuItem()
        updateSpoilerMenuItem()
        updatePollMenuItem()
        updateBroadcastMenuItem()
    }

    private val viewModel: ComposeMessageViewModel by lazy {
        ViewModelProvider(
            this,
            ComposeMessageViewModel.Factory(
                channelId,
                channel,
                replyTarget,
                replyAll,
                initialText,
                currentUserId,
                uploadFileUseCase,
                createMessageUseCase,
                createPollUseCase,
                postUseCase,
                getChannelUseCase,
                cacheDao,
                accountRepository,
                preferenceRepository
            )
        )[ComposeMessageViewModel::class.java]
    }

    private val channelId: String by lazy {
        arguments?.getString(BundleKey.ChannelId.name).orEmpty()
    }

    private val channel: Channel? by lazy {
        arguments?.let { BundleCompat.getParcelable(it, BundleKey.Channel.name, Channel::class.java) }
    }

    private val replyTarget: Message? by lazy {
        arguments?.let { BundleCompat.getParcelable(it, BundleKey.ReplyTarget.name, Message::class.java) }
    }
    private val replyAll: Boolean by lazy {
        arguments?.getBoolean(BundleKey.ReplyAll.name, true) ?: true
    }

    private var _binding: FragmentComposePostBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: ComposeThumbnailAdapter

    @Inject
    lateinit var getAccountListUseCase: GetAccountListUseCase

    @Inject
    lateinit var uploadFileUseCase: UploadFileUseCase

    @Inject
    lateinit var createMessageUseCase: CreateMessageUseCase

    @Inject
    lateinit var createPollUseCase: CreatePollUseCase

    @Inject
    lateinit var postUseCase: PostUseCase

    @Inject
    lateinit var getChannelUseCase: GetChannelUseCase

    @Inject
    lateinit var cacheDao: CacheDao

    @Inject
    lateinit var accountRepository: IAccountRepository

    private val hasAnotherAccounts by lazy { getAccountListUseCase.run(Unit).accounts.filterNot { it.id == currentUserId }.size > 1 }

    private val eventObserver = Observer<Event> {
        when (it) {
            Event.ShowAccountList -> showAccountList()
            is Event.Success -> listener?.onFinish()
            is Event.Failed -> {
                val message = ErrorCollections.getErrorMessage(requireContext(), it.t)
                com.google.android.material.snackbar.Snackbar.make(binding.root, message, com.google.android.material.snackbar.Snackbar.LENGTH_LONG).showAsError()
            }
        }
    }

    private val loadingObserver = Observer<Boolean> { loading ->
        binding.loadingLayout.visibility = if (loading) View.VISIBLE else View.GONE
        binding.viewRightActionMenuView.isEnabled = !loading
        binding.viewLeftActionMenuView.isEnabled = !loading
    }

    private val statusObserver = Observer<String?> { status ->
        binding.statusTextView.text = status
    }

    private fun showAccountList() {
        if (hasAnotherAccounts) return
        val fragment =
            ChangeAccountDialogFragment.newInstance(viewModel.currentUserIdLiveData.value.orEmpty())
        fragment.show(childFragmentManager, DialogKey.Accounts.name)
    }

    override fun onAttach(context: Context) {
        super.onAttach(context)
        listener = context as? Callback
    }

    @Inject
    lateinit var getCurrentAccountUseCase: GetCurrentAccountUseCase

    private val currentUserId: String by lazy {
        getCurrentAccountUseCase.run(Unit).account?.id.orEmpty()
    }

    private val initialText by lazy {
        arguments?.getString(BundleKey.InitialText.name)
    }
    private val channelTitle by lazy {
        arguments?.getString(BundleKey.ChannelTitle.name)
    }
    private val uriInfo by lazy {
        arguments?.let { BundleCompat.getParcelableArrayList(it, BundleKey.InitialPhoto.name, UriInfo::class.java) }
    }

    val pollPostBody
        get() = pollFragment?.let {
            val composePollViewModel =
                ViewModelProvider(it)[ComposePollFragment.ComposePollViewModel::class.java]
            composePollViewModel.generatedPollPostBody
        }

    private fun send() {
        viewModel.sendMessage(requireContext(), adapter.getItems(), pollPostBody)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel.event.observe(this, eventObserver)
        viewModel.counter.observe(this, counterObserver)
        viewModel.enablePoll.observe(this, enablePollObserver)
        uriInfo?.let { viewModel.media = it }

        childFragmentManager.setFragmentResultListener(RequestCode.Discard.name, this) { _, bundle ->
            if (bundle.getInt(BasicDialogFragment.ResponseKey.ResultCode.name) == Activity.RESULT_OK) {
                cancelToCompose(true)
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentComposePostBinding.inflate(inflater, container, false)
        return binding.root
    }


    private fun updatePhoto(data: Intent) {
        val editPhotoResult = EditPhotoActivity.parseIntent(data) ?: return
        val uriInfo = adapter.getItems()[editPhotoResult.index].copy(uri = editPhotoResult.uri)
        adapter.replace(uriInfo, editPhotoResult.index)
    }

    private val editPhotoLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        focusToEditText()
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.let { updatePhoto(it) }
        }
    }

    private val pickMultipleMediaLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            adapter.addAll(uris.map { UriInfo(it) })
            viewModel.previewAttachmentsVisibility.value = View.VISIBLE
        }
    }

    private val cameraDelegate = CameraDelegate(this) { uri ->
        adapter.add(UriInfo(uri))
        viewModel.previewAttachmentsVisibility.value = View.VISIBLE
    }


    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupToolbar()

        viewModel.loading.observe(viewLifecycleOwner, loadingObserver)
        viewModel.status.observe(viewLifecycleOwner, statusObserver)
        viewModel.canBroadcast.observe(viewLifecycleOwner) {
            updateBroadcastMenuItem()
        }
        viewModel.broadcastEnabled.observe(viewLifecycleOwner) {
            updateBroadcastMenuItem()
        }
        viewModel.isBroadcastRequested.observe(viewLifecycleOwner) {
            updateBroadcastMenuItem()
        }

        adapter = ComposeThumbnailAdapter(viewModel.media.toMutableList(), thumbnailAdapterListener)
        viewModel.previewAttachmentsVisibility.observe(viewLifecycleOwner) {
            binding.thumbnailRecyclerView.visibility = it
        }
        binding.thumbnailRecyclerView.adapter = adapter

        Util.setTintForToolbarIcons(
            binding.viewLeftActionMenuView.context,
            binding.viewLeftActionMenuView.menu
        )
        Util.setTintForToolbarIcons(
            binding.viewRightActionMenuView.context,
            binding.viewRightActionMenuView.menu
        )

        binding.viewLeftActionMenuView.setOnMenuItemClickListener(::onMenuItemClick)
        binding.viewRightActionMenuView.setOnMenuItemClickListener(::onMenuItemClick)

        findMenuItemWithinLeftMenu(R.id.menuLongPost)?.isVisible = false

        viewModel.replyTargetVisibility.observe(viewLifecycleOwner) {
            binding.replyTargetCardView.visibility = it
        }
        
        viewModel.replyTarget.observe(viewLifecycleOwner) { target ->
            target?.let {
                BindingUtil.loadAvatar(binding.replyAvatarImageView, it.user, User.AvatarSize.Small)
                binding.replyScreenNameTextView.text = it.username
                binding.replyNameTextView.text = it.name
                binding.replyDateTextView.text = DateUtil.getShortDateStr(requireContext(), it.createdAt)
                binding.replyBodyTextView.text = it.text
            }
        }

        viewModel.myAccountAvatarUrl.observe(viewLifecycleOwner) {
            BindingUtil.glideAvatarSrc(binding.myAccountAvatarImageView, it, isStream = false)
        }
        
        binding.myAccountAvatarImageView.setOnClickListener {
            viewModel.showAccountList()
        }
        
        suggestionAdapter = UserSuggestionAdapter { user ->
            Util.insertMention(binding.composeTextEditText, user.username)
        }
        binding.suggestionRecyclerView.adapter = suggestionAdapter

        viewModel.suggestions.observe(viewLifecycleOwner) {
            suggestionAdapter.submitList(it)
            binding.suggestionRecyclerView.visibility = if (it.isEmpty()) View.GONE else View.VISIBLE
        }
        
        binding.composeTextEditText.setText(viewModel.text.value)
        binding.composeTextEditText.doAfterTextChanged { 
            viewModel.text.value = it?.toString()
            viewModel.onTextChanged(it?.toString().orEmpty(), binding.composeTextEditText.selectionStart)
        }
        
        viewModel.counterStr.observe(viewLifecycleOwner) {
            binding.counterTextView.text = it
        }

        viewModel.text.observe(viewLifecycleOwner) { newText ->
            val textStr = newText.orEmpty()
            if (binding.composeTextEditText.text.toString() != textStr) {
                binding.composeTextEditText.setText(textStr)
                binding.composeTextEditText.setSelection(textStr.length)
            }
        }
        if (viewModel.initialized) {
            focusToEditText()
        } else {
            viewModel.initialized = true
        }
        syncMenuState()

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.updatePadding(
                left = systemBars.left,
                top = systemBars.top,
                right = systemBars.right,
                bottom = maxOf(systemBars.bottom, ime.bottom)
            )
            insets
        }
    }

    private fun setupToolbar() {
        binding.toolbar.title = when {
            replyTarget != null -> getString(R.string.compose_reply_title_template, replyTarget?.username)
            !channelTitle.isNullOrEmpty() -> channelTitle
            else -> getString(R.string.send_a_message)
        }
        binding.toolbar.setOnMenuItemClickListener(::onMenuItemClick)
        binding.toolbar.setNavigationOnClickListener {
            cancelToCompose()
        }
    }

    fun focusToEditText() {
        binding.composeTextEditText.requestFocus()
        Util.showKeyboard(binding.composeTextEditText)
    }

    private fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.home -> cancelToCompose()
            R.id.menuTakePhoto -> cameraDelegate.takePhoto()
            R.id.menuInsertPhoto -> pickMultipleMediaLauncher.launch(Constants.SUPPORTED_IMAGE_TYPES)
            R.id.menuNsfw -> toggleNSFW(item)
            R.id.menuPost -> send()
            R.id.menuSpoiler -> setSpoiler()
            R.id.menuPoll -> enablePoll()
            R.id.menuBroadcast -> toggleBroadcast(item)
        }
        return true
    }

    private fun toggleBroadcast(item: MenuItem) {
        val nextValue = !item.isChecked
        item.isChecked = nextValue
        Util.setTintForCheckableMenuItem(requireContext(), item)
        viewModel.isBroadcastRequested.value = nextValue
    }

    private fun enablePoll() {
        if (viewModel.enablePoll.value == true) return
        viewModel.enablePoll.value = true
    }

    private fun setSpoiler() {
        val spoiler = viewModel.spoiler
        val dialog = SpoilerDialogFragment.newInstance(spoiler)
        dialog.show(childFragmentManager, DialogKey.Spoiler.name)
    }

    private fun toggleNSFW(item: MenuItem) {
        val nextValue = !item.isChecked
        item.isChecked = nextValue
        Util.setTintForCheckableMenuItem(requireContext(), item)
        viewModel.nsfw.value = nextValue
    }


    fun cancelToCompose(force: Boolean = false): Boolean {
        val hasAnyMedia = adapter.getItems().isNotEmpty()
        val hasAnyRaw =
            viewModel.spoiler != null || pollPostBody != null
        val isChanged =
            viewModel.computedInitialText != viewModel.text.value || hasAnyMedia || hasAnyRaw
        if (!force && isChanged) {
            val fragment = BasicDialogFragment.Builder()
                .setMessage(R.string.discard_changes)
                .setPositive(R.string.discard)
                .setRequestKey(RequestCode.Discard.name)
                .build()
            fragment.show(childFragmentManager, DialogKey.Discard.name)
            return false
        } else {
            listener?.onFinish()
            return true
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    sealed class Event {
        object ShowAccountList : Event()
        object Success : Event()
        data class Failed(val t: Throwable) : Event()
    }


    class ComposeMessageViewModel(
        private val channelId: String,
        channelArg: Channel?,
        private val replyTargetArg: Message?,
        private val replyAll: Boolean,
        private val initialText: String? = null,
        currentUserId: String,
        private val uploadFileUseCase: UploadFileUseCase,
        private val createMessageUseCase: CreateMessageUseCase,
        private val createPollUseCase: CreatePollUseCase,
        private val postUseCase: PostUseCase,
        private val getChannelUseCase: GetChannelUseCase,
        cacheDao: CacheDao,
        private val accountRepository: IAccountRepository,
        preferenceRepository: IPreferenceRepository
    ) : ViewModel() {
        private val mentionDelegate = MentionViewModelDelegate(cacheDao, accountRepository, preferenceRepository, viewModelScope)
        val suggestions = mentionDelegate.suggestions
        
        fun onTextChanged(text: String, selectionStart: Int) {
            mentionDelegate.onTextChanged(text, selectionStart)
        }

        val event = SingleLiveEvent<Event>()
        val currentUserIdLiveData: MutableLiveData<String> =
            MutableLiveData<String>().apply { value = currentUserId }
        val myAccountAvatarUrl: LiveData<String> =
            currentUserIdLiveData.map {
                User.getAvatarUrl(
                    it,
                    User.AvatarSize.Large
                )
            }
        var spoiler: Spoiler? = null
        var media: List<UriInfo> = emptyList()
        var initialized: Boolean = false
        val nsfw = MutableLiveData<Boolean>().apply { value = false }
        val replyTarget = MutableLiveData<Message>().apply { value = replyTargetArg }
        val replyTargetVisibility: LiveData<Int> = replyTarget.map {
            if (it != null) View.VISIBLE else View.GONE
        }
        val text = MutableLiveData<String>().apply { value = "" }
        val maxLength = Constants.MAX_MESSAGE_TEXT_LENGTH
        val counter: LiveData<Int> = text.map {
            val text = it ?: ""
            maxLength - text.codePointCount(0, text.length)
        }
        val counterStr: LiveData<String> = counter.map { it.toString() }

        val channel = MutableLiveData<Channel?>().apply { value = channelArg }
        val canBroadcast: LiveData<Boolean> = channel.map {
            it != null && it.type != io.pnut.gamma.domain.model.ChannelType.PM.value &&
                    (it.acl.read.public || it.acl.read.anyUser)
        }
        val isBroadcastRequested = MutableLiveData<Boolean>().apply { value = false }
        val broadcastEnabled: LiveData<Boolean> = text.map {
            val length = it?.codePointCount(0, it.length) ?: 0
            length <= Constants.MAX_POST_TEXT_LENGTH
        }

        val previewAttachmentsVisibility = MutableLiveData<Int>().apply { value = View.GONE }
        private fun computeInitialText(channel: Channel?): String {
            if (channel?.isTwoPersonPm == true) {
                return if (initialText != null) "$initialText " else ""
            }

            val replyTargetUserUsername = replyTargetArg?.username
            val mentions = replyTargetArg?.content?.entities?.mentions?.map { it.text }?.toMutableList() ?: mutableListOf()
            if (replyTargetUserUsername != null) {
                mentions.add(0, replyTargetUserUsername)
            }
            
            val currentUsername = accountRepository.getDefaultAccount()?.screenName
            val uniqueMentions = mentions.distinctBy { it.lowercase() }
                .filterNot { it.equals(currentUsername, ignoreCase = true) }

            return when {
                uniqueMentions.isNotEmpty() -> {
                    if (replyAll) {
                        uniqueMentions.joinToString(" ") { "@$it" } + " "
                    } else {
                        "@${uniqueMentions.first()} "
                    }
                }
                initialText != null -> "$initialText "
                else -> ""
            }
        }

        val computedInitialText by lazy {
            computeInitialText(channel.value)
        }
        var enablePoll = MutableLiveData<Boolean>().apply { value = false }

        val loading = MutableLiveData<Boolean>().apply { value = false }
        val status = MutableLiveData<String?>()

        init {
            text.value = computedInitialText
            if (channelArg == null) {
                fetchChannel()
            }
        }

        private fun fetchChannel() {
            viewModelScope.launch {
                try {
                    val response = getChannelUseCase.run(channelId)
                    val fetchedChannel = response.data
                    val initialTextBeforeFetch = text.value
                    val initialTextWithNullChannel = computeInitialText(null)
                    channel.value = fetchedChannel
                    if (initialTextBeforeFetch == initialTextWithNullChannel) {
                        text.value = computeInitialText(fetchedChannel)
                    }
                } catch (_: Exception) {
                }
            }
        }

        fun showAccountList() = event.emit((Event.ShowAccountList))

        fun sendMessage(context: Context, adapterItems: List<UriInfo>, pollPostBody: PollPostBody?) {
            val text = text.value ?: return
            val isNsfw = nsfw.value ?: false
            val broadcast = isBroadcastRequested.value == true

            viewModelScope.launch {
                loading.value = true
                status.value = context.getString(R.string.uploading_images)
                
                try {
                    val cachedFiles = withContext(Dispatchers.IO) {
                        adapterItems.mapNotNull { uriInfo ->
                            copyUriToCache(context, uriInfo.uri)?.let { UriInfo(it) }
                        }
                    }

                    val raw = mutableMapOf<String, MutableList<RawValue>>()
                    spoiler?.let {
                        raw.getOrPut(Spoiler.TYPE) { mutableListOf() }.add(it)
                    }

                    val replacementFileRawList = withContext(Dispatchers.IO) {
                        cachedFiles.map {
                            val inputStream = context.contentResolver.openInputStream(it.uri)
                            val fileName = getFileName(context, it.uri)
                            val res = uploadFileUseCase.run(UploadFileInputData(it, inputStream, fileName)).postOEmbedRaw
                            inputStream?.close()

                            // Cleanup cache file
                            if (it.uri.scheme == "file") {
                                it.uri.path?.let { path -> File(path).delete() }
                            }

                            res
                        }
                    }

                    pollPostBody?.let {
                        status.value = context.getString(R.string.creating_poll)
                        val res = withContext(Dispatchers.IO) {
                            createPollUseCase.run(CreatePollInputData(it))
                        }
                        val pollNotice = PostPoll.createFromPoll(res.poll)
                        raw.getOrPut(PollNotice.TYPE) { mutableListOf() }.add(pollNotice)
                    }

                    replacementFileRawList.forEach {
                        raw.getOrPut(OEmbed.TYPE) { mutableListOf() }.add(it)
                    }

                    if (broadcast) {
                        status.value = context.getString(R.string.creating_post)
                        val postRaw = raw.toMutableMap()
                        postRaw.getOrPut(ChannelInvite.TYPE) { mutableListOf() }.add(ChannelInvite(channelId, null))
                        val postBody = PostBody(text, isNsfw = isNsfw, raw = postRaw.toMap())
                        val postRes = withContext(Dispatchers.IO) {
                            postUseCase.run(PostInputData(postBody, currentUserIdLiveData.value.orEmpty()))
                        }
                        
                        val broadcastItem = Broadcast(postRes.res.data.id, "https://posts.pnut.io/${postRes.res.data.id}")
                        raw.getOrPut(Broadcast.TYPE) { mutableListOf() }.add(broadcastItem)
                    }

                    val messageBody = PostBody(text, replyTarget.value?.id, isNsfw = isNsfw, raw = raw.toMap())
                    
                    status.value = context.getString(R.string.creating_message)
                    val createMessageOutput = withContext(Dispatchers.IO) {
                        createMessageUseCase.run(CreateMessageInputData(channelId, messageBody))
                    }
                    MessageReceiver.broadcast(context, createMessageOutput.res.data)
                    
                    event.emit(Event.Success)
                } catch (e: Exception) {
                    LogUtil.e(e.message)
                    event.emit(Event.Failed(e))
                } finally {
                    loading.value = false
                    status.value = null
                }
            }
        }

        private fun copyUriToCache(context: Context, uri: Uri): Uri? {
            if (uri.authority == "io.pnut.gamma.fileprovider") return uri
            return try {
                val inputStream = context.contentResolver.openInputStream(uri) ?: return null
                val extension = context.contentResolver.getType(uri)?.split("/")?.lastOrNull() ?: "jpg"
                val file = File(context.cacheDir, "upload_${System.currentTimeMillis()}_${(0..1000).random()}.$extension")
                file.outputStream().use { outputStream ->
                    inputStream.use { it.copyTo(outputStream) }
                }
                Uri.fromFile(file)
            } catch (e: Exception) {
                LogUtil.e(e.message)
                null
            }
        }

        private fun getFileName(context: Context, uri: Uri): String? {
            if (uri.scheme == "content") {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (index != -1) {
                            return cursor.getString(index)
                        }
                    }
                }
            }
            return uri.path?.let { File(it).name }
        }

        class Factory(
            private val channelId: String,
            private val channel: Channel?,
            private val replyTarget: Message?,
            private val replyAll: Boolean,
            private val initialText: String? = null,
            private val currentUserId: String,
            private val uploadFileUseCase: UploadFileUseCase,
            private val createMessageUseCase: CreateMessageUseCase,
            private val createPollUseCase: CreatePollUseCase,
            private val postUseCase: PostUseCase,
            private val getChannelUseCase: GetChannelUseCase,
            private val cacheDao: CacheDao,
            private val accountRepository: IAccountRepository,
            private val preferenceRepository: IPreferenceRepository
        ) :
            ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return ComposeMessageViewModel(
                    channelId,
                    channel,
                    replyTarget,
                    replyAll,
                    initialText,
                    currentUserId,
                    uploadFileUseCase,
                    createMessageUseCase,
                    createPollUseCase,
                    postUseCase,
                    getChannelUseCase,
                    cacheDao,
                    accountRepository,
                    preferenceRepository
                ) as T
            }
        }
    }

    companion object {
        fun newInstance(
            channelId: String,
            initialText: String? = null,
            initialPhoto: ArrayList<UriInfo>? = null,
            replyTarget: Message? = null,
            channelTitle: String? = null,
            channel: Channel? = null,
            replyAll: Boolean = true,
        ) = ComposeMessageFragment().apply {
            arguments = Bundle().apply {
                putString(BundleKey.ChannelId.name, channelId)
                putString(BundleKey.InitialText.name, initialText)
                putParcelableArrayList(BundleKey.InitialPhoto.name, initialPhoto)
                putParcelable(BundleKey.ReplyTarget.name, replyTarget)
                putString(BundleKey.ChannelTitle.name, channelTitle)
                putParcelable(BundleKey.Channel.name, channel)
                putBoolean(BundleKey.ReplyAll.name, replyAll)
            }
        }
    }
}
