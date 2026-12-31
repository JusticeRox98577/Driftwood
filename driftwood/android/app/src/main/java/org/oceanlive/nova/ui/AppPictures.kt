package org.oceanlive.nova.ui

import org.oceanlive.nova.R

/**
 * Driftwood's own pictures for the apps the car came with: most of those have Android's green robot, or a white sign that
 * can't be seen on a light page. One family, on nothing, for every look. Any other app keeps the icon it brings.
 */
internal object AppPictures {
    val ALL: Map<String, Int> = mapOf(
        "com.android.calendar" to R.drawable.app_com_android_calendar,
        "com.android.car.engineering.menu" to R.drawable.app_com_android_car_engineering_menu,
        "com.android.car.overview" to R.drawable.app_com_android_car_overview,
        "com.android.car.radio" to R.drawable.app_com_android_car_radio,
        "com.android.car.settings" to R.drawable.app_com_android_car_settings,
        "com.android.car.trust" to R.drawable.app_com_android_car_trust,
        "com.android.contacts" to R.drawable.app_com_android_contacts,
        "com.android.documentsui" to R.drawable.app_com_android_documentsui,
        "com.android.gallery3d" to R.drawable.app_com_android_gallery3d,
        "com.android.launcher" to R.drawable.app_com_android_launcher,
        "com.android.settings" to R.drawable.app_com_android_settings,
        "com.android.support.car.lenspicker" to R.drawable.app_com_android_support_car_lenspicker,
        "com.aws.pollyttsengine" to R.drawable.app_com_aws_pollyttsengine,
        "com.fisker.fiskerotainstaller" to R.drawable.app_com_fisker_fiskerotainstaller,
        "com.harman.analyticsconsent" to R.drawable.app_com_harman_analyticsconsent,
        "com.harman.apps" to R.drawable.app_com_harman_apps,
        "com.harman.fisker.hmi.engineermode" to R.drawable.app_com_harman_fisker_hmi_engineermode,
        "com.harman.myapplication" to R.drawable.app_com_harman_myapplication,
        "com.harman.sampleplayer" to R.drawable.app_com_harman_sampleplayer,
        "com.reecedunn.espeak" to R.drawable.app_com_reecedunn_espeak,
        "com.retechimagine.companion" to R.drawable.app_com_retechimagine_companion,
        "com.tomtom.ivi.fisker.product.fiskerapp" to R.drawable.app_com_tomtom_ivi_fisker_product_fiskerapp,
    )

    fun of(pkg: String): Int? = ALL[pkg]
}
