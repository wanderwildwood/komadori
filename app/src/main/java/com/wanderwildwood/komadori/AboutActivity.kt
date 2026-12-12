package com.wanderwildwood.komadori

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.wanderwildwood.komadori.house.AboutDialog
import com.wanderwildwood.komadori.house.AboutTheme

/**
 * The About and Licenses screens, the only Compose in the app: the shared HouseAbout, drawn in
 * MMD, over the same black ground as the viewfinder. The viewfinder is Views and never sees this;
 * Close (or Back) simply ends this activity and the shooting screen is under it as it was.
 */
class AboutActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AboutTheme { AboutDialog(onDismiss = { finish() }) } }
    }
}
