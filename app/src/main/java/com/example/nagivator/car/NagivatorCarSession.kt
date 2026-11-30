package com.example.nagivator.car

import android.content.Intent
import android.content.res.Configuration
import android.util.Log
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import com.example.nagivator.car.screens.CarHomeScreen
import com.example.nagivator.car.screens.CarSearchHelper
import com.example.nagivator.car.screens.CarSearchScreen

class NagivatorCarSession : Session() {
    private var homeScreen: CarHomeScreen? = null

    override fun onCreateScreen(intent: Intent): Screen {
        val screen = CarHomeScreen(carContext)
        homeScreen = screen
        val query = CarSearchHelper.extractQueryFromGeoUri(intent.dataString)
        if (!query.isNullOrBlank()) {
            Log.i("NagivatorCarSession", "onCreateScreen with geo intent query='$query'")
            carContext.getCarService(ScreenManager::class.java).push(screen)
            return CarSearchScreen(carContext, screen.surfaceRenderer, initialQuery = query)
        }
        return screen
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val query = CarSearchHelper.extractQueryFromGeoUri(intent.dataString)
        if (!query.isNullOrBlank()) {
            Log.i("NagivatorCarSession", "onNewIntent with geo intent query='$query'")
            val renderer = homeScreen?.surfaceRenderer ?: return
            carContext.getCarService(ScreenManager::class.java)
                .push(CarSearchScreen(carContext, renderer, initialQuery = query))
        }
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        super.onCarConfigurationChanged(newConfiguration)
        homeScreen?.surfaceRenderer?.requestRender()
    }
}
