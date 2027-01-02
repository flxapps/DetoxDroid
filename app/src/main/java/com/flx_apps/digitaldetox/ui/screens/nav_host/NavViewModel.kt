package com.flx_apps.digitaldetox.ui.screens.nav_host

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.flx_apps.digitaldetox.MainActivity
import com.flx_apps.digitaldetox.ui.screens.onboarding.OnboardingState
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.olshevski.navigation.reimagined.NavController
import dev.olshevski.navigation.reimagined.navController
import dev.olshevski.navigation.reimagined.navigate
import dev.olshevski.navigation.reimagined.pop
import dev.olshevski.navigation.reimagined.popUpTo
import dev.olshevski.navigation.reimagined.replaceAll
import timber.log.Timber
import javax.inject.Inject

/**
 * The view model for the navigation host. It is responsible for managing the navigation state.
 */
@HiltViewModel
class NavViewModel @Inject constructor(private val savedStateHandle: SavedStateHandle) :
    ViewModel() {
    companion object {
        private const val KEY_NAV_CONTROLLER = "navController"

        /**
         * A factory function that creates a [NavViewModel]. We need to set the [viewModelStoreOwner]
         * to the [MainActivity] in order to avoid creating multiple instances of the view model.
         */
        @Composable
        fun navViewModel(): NavViewModel =
            viewModel(viewModelStoreOwner = LocalActivity.current as MainActivity)
    }

    /**
     * The navigation controller that manages the navigation state. It lives in the saved state,
     * so the screens are still open when Android has ended the process in the background.
     */
    private val navController: NavController<NavigationRoutes> =
        savedStateHandle[KEY_NAV_CONTROLLER] ?: navController<NavigationRoutes>(
            startDestination = if (OnboardingState.shouldShowOnboarding()) {
                NavigationRoutes.Onboarding
            } else {
                NavigationRoutes.Home
            }
        ).also { savedStateHandle[KEY_NAV_CONTROLLER] = it }

    // You may either make navController public or just its backstack. The latter is convenient
    // when you don't want to expose navigation methods in the UI layer.
    val backstack get() = navController.backstack
    val isBackHandlerEnabled get() = navController.backstack.entries.size > 1

    /**
     * Handles the back press event.
     */
    fun onBackPress() {
        navController.pop()
    }

    /**
     * Leaves the onboarding flow: pops back when it was opened on top of another screen (e.g.
     * from the About screen), otherwise replaces it with the home screen (first run, where
     * onboarding is the only backstack entry).
     */
    fun exitOnboarding() {
        if (navController.backstack.entries.size > 1) {
            navController.pop()
        } else {
            navController.replaceAll(NavigationRoutes.Home)
        }
    }

    /**
     * Opens [route] for a link from outside the app, unless it is in front already or the
     * onboarding has to be finished first. The same screen with other arguments is replaced
     * rather than stacked on, and the start screen is gone back to.
     */
    fun openFromOutside(route: NavigationRoutes) {
        val current = navController.backstack.entries.lastOrNull()?.destination
        if (current == route || current == NavigationRoutes.Onboarding) return
        when {
            route == NavigationRoutes.Home -> {
                if (!navController.popUpTo(inclusive = false) { it == NavigationRoutes.Home }) {
                    navController.replaceAll(NavigationRoutes.Home)
                }
            }

            current != null && current::class == route::class -> {
                // through openRoute, which hands the screen its arguments
                navController.pop()
                openRoute(route)
            }

            else -> openRoute(route)
        }
    }

    /**
     * Opens [route] in place of the screen in front, so going back skips that screen: the setup
     * of a new group hands over to the group it made.
     */
    fun replaceRoute(route: NavigationRoutes) {
        navController.pop()
        openRoute(route)
    }

    /**
     * Opens a route from the [NavigationRoutes] enum.
     */
    fun openRoute(route: NavigationRoutes) {
        Timber.d("Navigating to $route")

        val routeString = route.toString()
        if (routeString.contains("(") && routeString.contains(")")) {
            kotlin.runCatching {
                // put all arguments into the saved state handle, so that they can be retrieved later from
                // child destinations
                val args = routeString.split("(", ")")[1].split(", ")
                for (arg in args) {
                    val split = arg.split("=")
                    if (split.size == 2) {
                        val (key, value) = split
                        savedStateHandle[key] = value
                    }
                }
            }.onFailure {
                Timber.e(it, "Failed to parse arguments from route $route")
            }
        }

        // navigate to the route
        navController.navigate(route)
    }
}