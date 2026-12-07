package io.pnut.gamma.presentation.fragment

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.DrawableRes
import androidx.appcompat.content.res.AppCompatResources
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.appbar.AppBarLayout
import kotlin.math.roundToInt
import io.pnut.gamma.domain.entity.PnutResponse
import io.pnut.gamma.domain.entity.UniquePageable
import io.pnut.gamma.domain.model.PageableItemWrapper
import io.pnut.gamma.domain.model.params.single.PaginationParam
import io.pnut.gamma.presentation.adapter.BaseListRecyclerViewAdapter
import io.pnut.gamma.presentation.util.InfiniteScrollListener
import io.pnut.gamma.presentation.util.SmoothScroller
import io.pnut.gamma.presentation.view.DividerIgnoreLastItem
import io.pnut.gamma.util.ErrorIntent
import io.pnut.gamma.util.LogUtil
import io.pnut.gamma.util.SingleLiveEvent
import kotlinx.coroutines.launch
import io.pnut.gamma.R
import io.pnut.gamma.presentation.util.Util
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding


abstract class BaseListFragment<T : UniquePageable, V : RecyclerView.ViewHolder> : BaseFragment(),
    SwipeRefreshLayout.OnRefreshListener,
    InfiniteScrollListener.Callback, Util.Scrollable {
    open val reverse = false

    private val listEventObserver = Observer<ListEvent> {
        @Suppress("UNCHECKED_CAST")
        when (it) {
            is ListEvent.ReceiveNewItems<*> -> receiveNewItems(
                it.response as PnutResponse<List<T>>,
                it.requestPager as PageableItemWrapper<T>?
            )
            is ListEvent.Failure -> failure(it.t)
            is ListEvent.Initialized -> initialized()
            is ListEvent.Clear -> adapter.clear()
            is ListEvent.Filter<*> -> {
                @Suppress("UNCHECKED_CAST")
                adapter.removeItemsBy(it.predicate as (T) -> Boolean)
            }
            is ListEvent.UpdateList -> {
                adapter.submitList(ArrayList(viewModel.items))
            }
        }
    }

    private var isPullToRefresh = false
    private var oldTopItemKey: String? = null
    protected var dividerItemDecoration: DividerIgnoreLastItem? = null

    private fun initialized() {
        viewModel.initialized = true
        adapter.submitList(ArrayList(viewModel.items))
        viewModel.loadNewItems()
        viewModel.loadMoreItems()
    }

    private fun failure(t: Throwable) {
        isPullToRefresh = false
        oldTopItemKey = null
        viewModel.loading.value = false
        ErrorIntent.broadcast(context ?: return, t)
        adapter.showRetryMessage()
    }

    override val initialized: Boolean
        get() = viewModel.initialized
    @DrawableRes
    open val dividerDrawable: Int = R.drawable.divider_inset

    private val infiniteScrollListener by lazy {
        InfiniteScrollListener(preferenceRepository.thresholdOfAutoPager, this)
    }

    open fun onReceiveNewItemsAfter() {}

    private fun receiveNewItems(
        response: PnutResponse<List<T>>,
        requestPager: PageableItemWrapper<T>?
    ) {
        LogUtil.d("receiveNewItems ${response.data.size}")
        val wasPullToRefresh = isPullToRefresh
        val prevTopKey = oldTopItemKey
        isPullToRefresh = false
        oldTopItemKey = null
        adapter.updateItems(requestPager, response) {
            var markerPos = -1
            if (wasPullToRefresh && prevTopKey != null) {
                val newIndex = viewModel.items.indexOfFirst { it.uniqueKey == prevTopKey }
                if (newIndex > 0) {
                    dividerItemDecoration?.markerItemKey = prevTopKey
                    markerPos = newIndex
                }
            }
            viewModel.loading.value = false
            viewModel.storeItems()
            onReceiveNewItemsAfter()
            if (wasPullToRefresh) {
                view?.post {
                    if (markerPos > 0) {
                        scrollToMarker(markerPos)
                    } else {
                        scrollToTop()
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        adapter.submitList(ArrayList(viewModel.items))
    }

    protected val adapter: BaseListRecyclerViewAdapter<T, V> by lazy {
        BaseListRecyclerViewAdapter(overrideOptions(defaultOptions))
    }

    private val defaultOptions by lazy {
        BaseListRecyclerViewAdapter.BaseListRecyclerViewAdapterOptions(
            viewModel.items, baseListListener, reverse
        )
    }

    open fun overrideOptions(
        options: BaseListRecyclerViewAdapter.BaseListRecyclerViewAdapterOptions<T, V>
    ): BaseListRecyclerViewAdapter.BaseListRecyclerViewAdapterOptions<T, V> {
        return options
    }

    abstract val viewModel: BaseListViewModel<T>

    private fun findAppBarLayout(view: View?): AppBarLayout? {
        var v: View? = view
        while (v != null) {
            if (v is AppBarLayout) return v
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    val child = v.getChildAt(i)
                    if (child is AppBarLayout) return child
                }
            }
            val parent = v.parent
            v = parent as? View
        }
        return null
    }

    protected open fun scrollToMarker(markerPosition: Int) {
        val currentView = view ?: return
        val recyclerView = getRecyclerView(currentView)
        val density = resources.displayMetrics.density
        val scrollAmount = (110 * density).roundToInt()
        recyclerView.smoothScrollBy(0, -scrollAmount)
    }

    override fun scrollToTop() {
        val currentView = view ?: return
        findAppBarLayout(currentView)?.setExpanded(true, true)
        val recyclerView = getRecyclerView(currentView)
        val layoutManager = recyclerView.layoutManager as? LinearLayoutManager
        if (layoutManager != null) {
            val firstVisible = layoutManager.findFirstVisibleItemPosition()
            if (firstVisible > 10) {
                recyclerView.scrollToPosition(10)
            }
            context?.let { layoutManager.startSmoothScroll(SmoothScroller(it)) }
        } else {
            recyclerView.smoothScrollToPosition(0)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel.listEvent.observe(this, listEventObserver)
        val load = if (savedInstanceState == null) {
            viewModel.loadCache()
            true
        } else {
            false
        }
        if (!load) {
            viewModel.listEvent.postValue(ListEvent.Initialized)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(getFragmentLayout(), container, false)
    }

    protected open fun getFragmentLayout(): Int = R.layout.fragment_base_list
    protected open fun getRecyclerView(view: View): RecyclerView = view.findViewById(R.id.baseList)


    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val recyclerView = getRecyclerView(view)
        setupRecyclerView(recyclerView)
        val swipeRefreshLayout = getSwipeRefreshLayout(view)
        val loadingIndicator = view.findViewById<View>(R.id.loadingIndicator)
        swipeRefreshLayout.setOnRefreshListener(this)
        viewModel.loading.observe(viewLifecycleOwner) { isLoading ->
            if (!isLoading) {
                swipeRefreshLayout.isRefreshing = false
                loadingIndicator?.visibility = View.GONE
            } else if (!swipeRefreshLayout.isRefreshing) {
                loadingIndicator?.visibility = View.VISIBLE
            }
        }

        ViewCompat.setOnApplyWindowInsetsListener(recyclerView) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.updatePadding(bottom = maxOf(systemBars.bottom, ime.bottom) + resources.getDimensionPixelSize(R.dimen.margin_list_bottom))
            insets
        }
    }

    private fun setupRecyclerView(recyclerView: RecyclerView) {
        recyclerView.adapter = adapter
        val decoration =
            DividerIgnoreLastItem(context, DividerIgnoreLastItem.VERTICAL, reverse)
        val divider = AppCompatResources.getDrawable(requireContext(), dividerDrawable)!!
        decoration.setDrawable(divider)
        dividerItemDecoration = decoration
        recyclerView.addItemDecoration(decoration)
        recyclerView.addOnScrollListener(infiniteScrollListener)
    }

    override fun onDestroyView() {
        getRecyclerView(requireView()).removeOnScrollListener(infiniteScrollListener)
        super.onDestroyView()
    }

    override fun onRefresh() {
        isPullToRefresh = true
        oldTopItemKey = viewModel.items.firstOrNull { it is PageableItemWrapper.Item }?.uniqueKey
        viewModel.loadNewItems()
    }

    override fun onLoadMore() {
        viewModel.loadMoreItems()
    }

    sealed class ListEvent {
        data class ReceiveNewItems<T : UniquePageable>(
            val response: PnutResponse<List<T>>,
            val requestPager: PageableItemWrapper<T>?
        ) :
            ListEvent()

        data class Failure(val t: Throwable) : ListEvent()
        object Initialized : ListEvent()
        object Clear : ListEvent()
        data class Filter<T : UniquePageable>(val predicate: (T) -> Boolean) : ListEvent()
        object UpdateList : ListEvent()
    }

    abstract class BaseListViewModel<T : UniquePageable> : ViewModel() {
        var initialized = false
        val items = ArrayList<PageableItemWrapper<T>>()
        val loading = MutableLiveData<Boolean>().apply { value = false }
        private var lastPagination: PaginationParam? = null
        val listEvent = SingleLiveEvent<ListEvent>()

        fun loadNewItems() {
            if (loading.value == true) return
            val pager = PageableItemWrapper.Pager<T>(
                minId = items.firstOrNull()?.getSinceId(),
                virtual = true
            )
            loadItems(pager)
        }

        fun loadMoreItems() {
            if (loading.value == true) return
            val lastItem = items.lastOrNull()
            if (lastItem !is PageableItemWrapper.Pager) return
            if (!lastItem.more) return
            loadItems(lastItem)
        }

        abstract suspend fun getItems(requestPager: PageableItemWrapper.Pager<T>?): PnutResponse<List<T>>

        open suspend fun onReceiveNewItems(response: PnutResponse<List<T>>) {}

        fun loadSegmentItems(requestPager: PageableItemWrapper.Pager<T>) {
            loadItems(requestPager)
        }

        protected fun loadItems(requestPager: PageableItemWrapper.Pager<T>?) {
            // prevent to send same request multi time
            if (loading.value == true) return
            loading.value = true
            LogUtil.d("requestPager $requestPager")
            viewModelScope.launch {
                try {
                    val it = getItems(requestPager)
                    onReceiveNewItems(it)
                    listEvent.postValue(ListEvent.ReceiveNewItems(it, requestPager))
                } catch (it: Exception) {
                    LogUtil.e(it.message ?: "no message")
                    loading.postValue(false)
                    listEvent.postValue(ListEvent.Failure(it))
                    lastPagination = null
                }
            }
        }

        open fun loadCache() {
            listEvent.postValue(ListEvent.Initialized)
        }

        open fun storeItems() {
        }

        fun clearItems() {
            items.clear()
            lastPagination = null
            storeItems()
            listEvent.postValue(ListEvent.Clear)
        }

        fun filterItems(predicate: (T) -> Boolean) {
            val iterator = items.iterator()
            while (iterator.hasNext()) {
                val wrapper = iterator.next()
                if (wrapper is PageableItemWrapper.Item && predicate(wrapper.item)) {
                    iterator.remove()
                }
            }
            storeItems()
            listEvent.postValue(ListEvent.Filter(predicate))
        }
    }

    protected open fun getSwipeRefreshLayout(view: View): SwipeRefreshLayout =
        view.findViewById(R.id.swipeRefreshLayout)

    abstract val baseListListener: BaseListRecyclerViewAdapter.IBaseList<T, V>
}