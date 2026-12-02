package com.keel.auto.core.carbridge

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

/**
 * Android Auto keyboard [SearchTemplate] screen opened automatically when the driver taps an
 * editable HTML `<input>`, `<textarea>`, or `contenteditable` element in the offscreen browser.
 */
class CarWebInputScreen(
    carContext: CarContext,
    private val dependencies: CarBridgeDependencies,
    private val request: CarBrowserInputRequest
) : Screen(carContext) {
    private var currentText: String = if (request.isPassword) "" else request.initialText
    private var handled: Boolean = false

    private val searchCallback =
        object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(searchText: String) {
                currentText = searchText
            }

            override fun onSearchSubmitted(searchText: String) {
                currentText = searchText
                submitAndPop(text = searchText, submit = request.submitOnDone)
            }
        }

    init {
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    if (!handled) {
                        handled = true
                        dependencies.browserController?.dismissInputRequest()
                    }
                }
            }
        )
    }

    override fun onGetTemplate(): Template {
        val listBuilder =
            ItemList
                .Builder()
                .addItem(buildSubmitRow())
                .addItem(buildApplyRow())
                .addItem(buildClearRow())

        val builder =
            SearchTemplate
                .Builder(searchCallback)
                .setHeaderAction(Action.BACK)
                .setSearchHint(resolveHint())
                .setShowKeyboardByDefault(true)
                .setItemList(listBuilder.build())
        if (currentText.isNotEmpty()) {
            builder.setInitialSearchText(currentText)
        }
        return builder.build()
    }

    private fun resolveHint(): String {
        val fallbackRes =
            if (request.isPassword) {
                R.string.car_browser_input_hint_password
            } else {
                R.string.car_browser_input_hint
            }
        return request.hint.ifBlank { carContext.getString(fallbackRes) }
    }

    private fun buildSubmitRow(): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_search))
        .setTitle(carContext.getString(R.string.car_browser_input_submit_title))
        .addText(carContext.getString(R.string.car_browser_input_submit_desc))
        .setOnClickListener {
            submitAndPop(text = currentText, submit = true)
        }
        .build()

    private fun buildApplyRow(): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_browser))
        .setTitle(carContext.getString(R.string.car_browser_input_apply_title))
        .addText(carContext.getString(R.string.car_browser_input_apply_desc))
        .setOnClickListener {
            submitAndPop(text = currentText, submit = false)
        }
        .build()

    private fun buildClearRow(): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_stop))
        .setTitle(carContext.getString(R.string.car_browser_input_clear_title))
        .addText(carContext.getString(R.string.car_browser_input_clear_desc))
        .setOnClickListener {
            submitAndPop(text = "", submit = false)
        }
        .build()

    private fun submitAndPop(text: String, submit: Boolean) {
        if (handled) return
        handled = true
        dependencies.browserController?.submitInputText(text, submit)
        if (screenManager.stackSize > 1 && screenManager.top === this) {
            screenManager.pop()
        }
    }
}
