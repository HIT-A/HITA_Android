package cn.limpu.hita.ui.main.homework

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import cn.limpu.hita.R
import cn.limpu.hita.ui.design.HitaComposeTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@AndroidEntryPoint
class HomeworkFragment : Fragment() {
    private val viewModel: HomeworkViewModel by viewModels()
    private val openAllDates = mutableStateOf(false)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val standaloneHost = activity as? HomeworkActivity
        return ComposeView(requireContext()).apply {
            id = R.id.homework_page_content
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                HitaComposeTheme {
                    val content: @Composable () -> Unit = {
                        HomeworkScreen(
                            viewModel,
                            openAllDates = openAllDates.value,
                            onOpenAllDatesHandled = { openAllDates.value = false },
                        )
                    }
                    if (standaloneHost == null) content() else standaloneHost.HomeworkPage(content)
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        parentFragmentManager.setFragmentResultListener(OPEN_ALL_DATES, viewLifecycleOwner) { _, _ ->
            openAllDates.value = true
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    viewModel.refreshToday()
                    delay(60_000)
                }
            }
        }
    }

    internal companion object {
        const val OPEN_ALL_DATES = "homework.open_all_dates"
    }
}
