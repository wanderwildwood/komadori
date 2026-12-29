package com.wanderwildwood.komadori.house

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.wanderwildwood.komadori.BuildConfig
import com.wanderwildwood.komadori.R

/**
 * This app's About: only the words and the address. The dialog, its pages, its one Close button,
 * the Licenses page, the links and the llama are the shared HouseAbout.kt, the same in every app.
 */
@Composable
fun AboutDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val data = AboutData(
        title = stringResource(R.string.about_title, BuildConfig.VERSION_NAME),
        sections = listOf(
            AboutSection(null, stringResource(R.string.about_what)),
            AboutSection(stringResource(R.string.guide_first_title), stringResource(R.string.guide_first)),
            AboutSection(stringResource(R.string.guide_deep_title), stringResource(R.string.guide_deep)),
            AboutSection(stringResource(R.string.about_privacy_head), stringResource(R.string.about_privacy)),
            AboutSection(null, stringResource(R.string.legal_updated)),
            AboutSection(stringResource(R.string.privacy_who_title), stringResource(R.string.privacy_who)),
            AboutSection(stringResource(R.string.privacy_contact_title), stringResource(R.string.privacy_contact)),
            AboutSection(stringResource(R.string.privacy_rights_title), stringResource(R.string.privacy_rights)),
            AboutSection(stringResource(R.string.privacy_basis_title), stringResource(R.string.privacy_basis)),
            AboutSection(null, stringResource(R.string.privacy_kept)),
            AboutSection(null, stringResource(R.string.privacy_home)),
            AboutSection(stringResource(R.string.about_terms_head), stringResource(R.string.about_terms)),
            AboutSection(null, stringResource(R.string.legal_updated)),
            AboutSection(stringResource(R.string.about_credits_head), stringResource(R.string.about_credits)),
        ),
        sourceUrl = SOURCE_URL,
    )
    val labels = AboutLabels(
        close = stringResource(R.string.about_close),
        licences = stringResource(R.string.about_licences),
        feedTheLlamas = stringResource(R.string.about_feed_the_llamas),
        noBrowser = { address -> context.getString(R.string.about_no_browser_address, address) },
        writeTo = { address -> context.getString(R.string.about_write_to, address) },
        noMailApp = { address -> context.getString(R.string.about_no_mail_app, address) },
        openDrawer = { heading -> context.getString(R.string.about_open_drawer, heading) },
        closeDrawer = { heading -> context.getString(R.string.about_close_drawer, heading) },
        intro = stringResource(R.string.about_intro_head),
        contact = stringResource(R.string.about_contact_head),
        links = stringResource(R.string.about_links_head),
    )
    HouseAboutDialog(data, labels, R.drawable.llama_white, onDismiss)
}
