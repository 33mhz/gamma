package io.pnut.gamma.presentation.fragment

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import android.text.format.DateFormat
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.chip.Chip
import dagger.hilt.android.AndroidEntryPoint
import io.pnut.gamma.R
import io.pnut.gamma.databinding.FragmentChannelInfoBinding
import io.pnut.gamma.domain.entity.Channel
import io.pnut.gamma.domain.entity.raw.ChatSettings
import io.pnut.gamma.domain.model.io.SubscribeChannelInputData
import io.pnut.gamma.domain.model.io.MuteChannelInputData
import io.pnut.gamma.domain.repository.IAccountRepository
import io.pnut.gamma.domain.usecases.GetChannelUseCase
import io.pnut.gamma.domain.usecases.SubscribeChannelUseCase
import io.pnut.gamma.domain.usecases.MuteChannelUseCase
import io.pnut.gamma.presentation.activity.ComposeMessageActivity
import io.pnut.gamma.presentation.util.navigateTo
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class ChannelInfoDialogFragment : BottomSheetDialogFragment() {

    @Inject
    lateinit var getChannelUseCase: GetChannelUseCase

    @Inject
    lateinit var subscribeChannelUseCase: SubscribeChannelUseCase

    @Inject
    lateinit var muteChannelUseCase: MuteChannelUseCase

    @Inject
    lateinit var accountRepository: IAccountRepository

    private var _binding: FragmentChannelInfoBinding? = null
    private val binding get() = _binding!!

    private var currentChannel: Channel? = null

    private val channelId by lazy { arguments?.getString(BUNDLE_KEY_CHANNEL_ID) ?: "" }
    private val isPm by lazy { arguments?.getBoolean(BUNDLE_KEY_IS_PM) ?: false }
    private val roomTitle by lazy { arguments?.getString(BUNDLE_KEY_ROOM_TITLE) }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentChannelInfoBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val roomNumber = getString(R.string.room, channelId)
        val initialTitle = roomTitle
        if (!initialTitle.isNullOrBlank() && initialTitle != roomNumber) {
            binding.titleTextView.text = initialTitle
            binding.roomNumberTextView.text = roomNumber
            binding.roomNumberTextView.isVisible = true
        } else {
            binding.titleTextView.text = roomNumber
            binding.roomNumberTextView.isVisible = false
        }
        fetchChannelInfo()
    }

    private fun fetchChannelInfo() {
        lifecycleScope.launch {
            try {
                val response = getChannelUseCase.run(channelId)
                currentChannel = response.data
                updateUi(response.data)
            } catch (_: Exception) {
            }
        }
    }

    private fun getChannelTitle(channel: Channel): String {
        val chatSettings = ChatSettings.getChatSettings(channel.raw)
        val name = chatSettings?.name
        if (!name.isNullOrBlank()) return name

        val myId = accountRepository.getStoredIds().firstOrNull()
        val users = channel.acl.write.users?.filter { it.id != myId }
        if (!users.isNullOrEmpty()) {
            return '@' + users.joinToString(", @") { it.username }
        }

        return channel.user?.username ?: ""
    }

    private fun updateUi(channel: Channel) {
        val chatSettings = ChatSettings.getChatSettings(channel.raw)
        val roomNumber = getString(R.string.room, channel.id)
        val channelTitle = getChannelTitle(channel)
        val titleToShow = channelTitle.ifBlank { roomTitle }

        if (!titleToShow.isNullOrBlank() && titleToShow != roomNumber) {
            binding.titleTextView.text = titleToShow
            binding.roomNumberTextView.text = roomNumber
            binding.roomNumberTextView.isVisible = true
        } else {
            binding.titleTextView.text = roomNumber
            binding.roomNumberTextView.isVisible = false
        }

        val description = chatSettings?.description?.text
        binding.descriptionTextView.text = description
        binding.descriptionTextView.isVisible = !description.isNullOrBlank()

        if (!isPm && chatSettings?.categories != null && chatSettings.categories.isNotEmpty()) {
            binding.categoriesChipGroup.isVisible = true
            binding.categoriesChipGroup.removeAllViews()
            chatSettings.categories.forEach { category ->
                val chip = Chip(requireContext())
                chip.text = category.value.replaceFirstChar { it.uppercase() }
                chip.setOnClickListener {
                    val fragment = SearchFragment.newInstance(
                        initialType = SearchFragment.SearchType.Chat,
                        initialCategories = category.value
                    )
                    navigateTo(fragment, "search_category_${category.value}")
                    dismiss()
                }
                binding.categoriesChipGroup.addView(chip)
            }
        }

        binding.privacyContainer.isVisible = !isPm
        if (!isPm) {
            binding.privacyIcon.text = getString(if (channel.acl.read.public) R.string.public_room else R.string.private_room)
            binding.privacyIcon.setCompoundDrawablesWithIntrinsicBounds(
                if (channel.acl.read.public) R.drawable.ic_public_black_24dp else R.drawable.ic_person_black_24dp,
                0, 0, 0
            )
        }

        binding.subscribersTextView.text = channel.counts.subscribers?.toString()
        binding.subscribersTextView.isVisible = channel.counts.subscribers != null
        binding.subscribersContainer.setOnClickListener {
            val fragment = SubscriberListFragment.newInstance(channel.id, channel.counts.subscribers)
            navigateTo(fragment, "subscribers")
            dismiss()
        }
        binding.messagesTextView.text = String.format(Locale.US, "%,d", channel.counts.messages)
        binding.createdTextView.text = DateFormat.format(getString(R.string.date_format_yyyy_mm_dd), channel.createdAt)

        binding.subscribeSwitch.isChecked = channel.youSubscribed
        binding.subscribeSwitch.setOnClickListener {
            toggleSubscribe()
        }

        binding.muteSwitch.isChecked = channel.youMuted
        binding.muteSwitch.setOnClickListener {
            toggleMute()
        }

        binding.inviteButton.isVisible = !isPm && (channel.acl.write.anyUser || channel.acl.read.anyUser)
        binding.inviteButton.setOnClickListener {
            val intent = ComposeMessageActivity.newIntentForNewPm(requireContext(), inviteChannelId = channel.id)
            startActivity(intent)
            dismiss()
        }
    }

    private fun toggleSubscribe() {
        val channel = currentChannel ?: return
        lifecycleScope.launch {
            binding.subscribeSwitch.isEnabled = false
            try {
                val newState = !channel.youSubscribed
                val response = subscribeChannelUseCase.run(SubscribeChannelInputData(channelId, newState))
                currentChannel = response.res.data
                updateUi(currentChannel!!)
            } catch (_: Exception) {
                binding.subscribeSwitch.isChecked = channel.youSubscribed
            } finally {
                binding.subscribeSwitch.isEnabled = true
            }
        }
    }

    private fun toggleMute() {
        val channel = currentChannel ?: return
        lifecycleScope.launch {
            binding.muteSwitch.isEnabled = false
            try {
                val newState = !channel.youMuted
                val response = muteChannelUseCase.run(MuteChannelInputData(channelId, newState))
                currentChannel = response.res.data
                updateUi(currentChannel!!)
            } catch (_: Exception) {
                binding.muteSwitch.isChecked = channel.youMuted
            } finally {
                binding.muteSwitch.isEnabled = true
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val BUNDLE_KEY_CHANNEL_ID = "channel_id"
        private const val BUNDLE_KEY_IS_PM = "is_pm"
        private const val BUNDLE_KEY_ROOM_TITLE = "room_title"

        fun newInstance(channelId: String, isPm: Boolean, roomTitle: String? = null) = ChannelInfoDialogFragment().apply {
            arguments = Bundle().apply {
                putString(BUNDLE_KEY_CHANNEL_ID, channelId)
                putBoolean(BUNDLE_KEY_IS_PM, isPm)
                putString(BUNDLE_KEY_ROOM_TITLE, roomTitle)
            }
        }
    }
}
