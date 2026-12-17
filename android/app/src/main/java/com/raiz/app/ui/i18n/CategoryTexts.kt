package com.raiz.app.ui.i18n

import androidx.annotation.StringRes
import com.raiz.app.R
import com.raiz.app.data.model.MerchantCategory

/** El nombre de la categoría en el idioma de la app. */
@StringRes
fun MerchantCategory.textRes(): Int = when (this) {
    MerchantCategory.CAFE -> R.string.common_category_cafe
    MerchantCategory.RESTAURANTE -> R.string.common_category_restaurant
    MerchantCategory.ARTESANIA -> R.string.common_category_crafts
    MerchantCategory.TIENDA -> R.string.common_category_shop
    MerchantCategory.CULTURA -> R.string.common_category_culture
    MerchantCategory.HOSPEDAJE -> R.string.common_category_lodging
    MerchantCategory.OTRO -> R.string.common_category_other
}
