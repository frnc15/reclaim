package com.reclaim.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument

/**
 * Three screens, in the order the product is actually used.
 *
 * Status is the only entry point, so the back stack always has somewhere to land: an earned grant is
 * worthless if leaving the challenge screen strands the user in a dead end.
 *
 * The `target` segment is either the literal `pool` or a package name. Both are safe inside a path, which
 * is why the [com.reclaim.core.domain.model.GrantTarget] key form (`app:com.example`) is not used here —
 * a scheme-like colon in a route invites encoding bugs for no benefit.
 */
internal object Routes {
    const val STATUS = "status"
    const val EARN = "earn/{${EarnViewModel.ARG_TARGET}}"
    const val RUN = "run/{${ChallengeRunnerViewModel.ARG_CHALLENGE}}/{${EarnViewModel.ARG_TARGET}}"

    fun earn(target: String) = "earn/$target"
    fun run(challengeId: String, target: String) = "run/$challengeId/$target"
}

@Composable
fun ReclaimNavHost(
    nav: NavHostController,
    pendingTarget: String?,
    onTargetHandled: () -> Unit,
) {
    // The intervention wall hands over the app that ran out of minutes; arriving with one means the earn
    // list is the screen the user wanted, not the dashboard.
    LaunchedEffect(pendingTarget) {
        if (pendingTarget != null) {
            nav.navigate(Routes.earn(pendingTarget))
            onTargetHandled()
        }
    }

    NavHost(navController = nav, startDestination = Routes.STATUS) {
        composable(Routes.STATUS) {
            EnforcementScreen(
                onEarn = { target -> nav.navigate(Routes.earn(target)) },
            )
        }
        composable(
            route = Routes.EARN,
            arguments = listOf(navArgument(EarnViewModel.ARG_TARGET) { type = NavType.StringType }),
        ) { entry ->
            val target = entry.arguments?.getString(EarnViewModel.ARG_TARGET).orEmpty()
            EarnScreen(
                onBack = { nav.popBackStack() },
                onOpen = { challengeId -> nav.navigate(Routes.run(challengeId, target)) },
            )
        }
        composable(
            route = Routes.RUN,
            arguments = listOf(
                navArgument(ChallengeRunnerViewModel.ARG_CHALLENGE) { type = NavType.StringType },
                navArgument(EarnViewModel.ARG_TARGET) { type = NavType.StringType },
            ),
        ) { entry ->
            val target = entry.arguments?.getString(EarnViewModel.ARG_TARGET).orEmpty()
            ChallengeRunnerScreen(
                // The exit button promises the offers, so it has to land there: popping to the dashboard
                // would leave the tally it just showed wrong, and the next offer unread.
                onExit = {
                    if (!nav.popBackStack(Routes.earn(target), inclusive = false)) {
                        nav.navigate(Routes.earn(target))
                    }
                },
                onDone = { nav.popBackStack(Routes.STATUS, inclusive = false) },
            )
        }
    }
}
