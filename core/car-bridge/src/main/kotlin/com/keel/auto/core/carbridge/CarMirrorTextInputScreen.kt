package com.keel.auto.core.carbridge

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template

/**
 * Native Android Auto [SearchTemplate] screen that lets the driver type on the car keyboard
 * and inject text into the currently focused field on the mirrored phone.
 */
class CarMirrorTextInputScreen(carContext: CarContext, private val dependencies: CarBridgeDependencies) :
    Screen(carContext) {
    private var currentText: String = ""

    private val searchCallback =
        object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(searchText: String) {
                currentText = searchText
                invalidate()
            }

            override fun onSearchSubmitted(searchText: String) {
                currentText = searchText
                submitText(searchText)
            }
        }

    override fun onGetTemplate(): Template {
        val listBuilder =
            ItemList
                .Builder()
                .setNoItemsMessage(carContext.getString(R.string.car_mirror_text_input_empty))
                .addItem(buildSendPreviewRow())

        return SearchTemplate
            .Builder(searchCallback)
            .setHeaderAction(Action.BACK)
            .setSearchHint(carContext.getString(R.string.car_mirror_text_input_hint))
            .setShowKeyboardByDefault(true)
            .setItemList(listBuilder.build())
            .build()
    }

    private fun buildSendPreviewRow(): Row {
        val preview = currentText.ifBlank { carContext.getString(R.string.car_mirror_text_input_send_desc) }
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_search))
            .setTitle(carContext.getString(R.string.car_mirror_text_input_send_title))
            .addText(preview)
            .setOnClickListener {
                if (currentText.isNotEmpty()) {
                    submitText(currentText)
                } else {
                    showCarToast(carContext, carContext.getString(R.string.car_mirror_text_input_empty))
                }
            }
            .build()
    }

    private fun submitText(text: String) {
        val sent = dependencies.mirrorProController?.injectText(text) == true
        if (sent) {
            showCarToast(carContext, carContext.getString(R.string.car_mirror_text_input_sent))
            popToMirrorOrRoot(this)
        } else {
            showCarToast(
                carContext,
                carContext.getString(R.string.car_mirror_text_input_focus_required),
                CarToast.LENGTH_LONG
            )
        }
    }
}
