package com.dodo.agent.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.dodo.agent.DodoApplication
import com.dodo.agent.ui.components.DodoColors
import com.dodo.agent.ui.home.DodoHomeScreen
import com.dodo.agent.ui.models.ModelSetupScreen
import com.dodo.agent.ui.onboarding.PermissionsSetupScreen
import com.dodo.agent.ui.onboarding.WelcomeScreen
import com.dodo.agent.ui.settings.DodoSettingsScreen

private enum class DodoRoute {
    WELCOME,
    PERMISSIONS,
    MODELS_ONBOARDING,
    HOME,
    SETTINGS,
    MODELS_MANAGE,
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as DodoApplication

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = DodoColors.Accent,
                    background = DodoColors.Background,
                    surface = DodoColors.Surface,
                    onBackground = Color.White,
                    onSurface = Color.White,
                )
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = DodoColors.Background) {
                    DodoRootApp(app)
                }
            }
        }
    }
}

@Composable
private fun DodoRootApp(app: DodoApplication) {
    val settings by app.preferences.settings.collectAsState()
    var route by remember {
        mutableStateOf(if (settings.onboardingCompleted) DodoRoute.HOME else DodoRoute.WELCOME)
    }

    BackHandler(enabled = route != DodoRoute.HOME && route != DodoRoute.WELCOME) {
        route = when (route) {
            DodoRoute.PERMISSIONS -> DodoRoute.WELCOME
            DodoRoute.MODELS_ONBOARDING -> DodoRoute.PERMISSIONS
            DodoRoute.SETTINGS -> DodoRoute.HOME
            DodoRoute.MODELS_MANAGE -> DodoRoute.SETTINGS
            else -> DodoRoute.HOME
        }
    }

    AnimatedContent(
        targetState = route,
        transitionSpec = {
            val forward = targetState.ordinal >= initialState.ordinal
            val slideIn = slideInHorizontally(tween(280)) { if (forward) it / 4 else -it / 4 }
            val slideOut = slideOutHorizontally(tween(240)) { if (forward) -it / 5 else it / 5 }
            (fadeIn(tween(260)) + slideIn) togetherWith (fadeOut(tween(200)) + slideOut)
        },
        label = "dodo_nav",
    ) { current ->
        when (current) {
            DodoRoute.WELCOME -> WelcomeScreen(
                onGetStarted = { route = DodoRoute.PERMISSIONS },
            )

            DodoRoute.PERMISSIONS -> PermissionsSetupScreen(
                onBack = { route = DodoRoute.WELCOME },
                onContinue = { route = DodoRoute.MODELS_ONBOARDING },
            )

            DodoRoute.MODELS_ONBOARDING -> ModelSetupScreen(
                modelManager = app.modelManager,
                preferences = app.preferences,
                isOnboarding = true,
                onBack = { route = DodoRoute.PERMISSIONS },
                onFinish = {
                    app.preferences.markOnboardingCompleted()
                    route = DodoRoute.HOME
                },
            )

            DodoRoute.HOME -> DodoHomeScreen(
                preferences = app.preferences,
                onOpenSettings = { route = DodoRoute.SETTINGS },
            )

            DodoRoute.SETTINGS -> DodoSettingsScreen(
                preferences = app.preferences,
                modelManager = app.modelManager,
                memoryStore = app.memoryStore,
                onBack = { route = DodoRoute.HOME },
                onOpenModelManager = { route = DodoRoute.MODELS_MANAGE },
                onReplayIntro = {
                    app.preferences.resetOnboarding()
                    route = DodoRoute.WELCOME
                },
            )

            DodoRoute.MODELS_MANAGE -> ModelSetupScreen(
                modelManager = app.modelManager,
                preferences = app.preferences,
                isOnboarding = false,
                onBack = { route = DodoRoute.SETTINGS },
                onFinish = { route = DodoRoute.SETTINGS },
            )
        }
    }
}
