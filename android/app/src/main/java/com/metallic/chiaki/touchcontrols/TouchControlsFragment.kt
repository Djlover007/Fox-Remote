// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.touchcontrols

import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.metallic.chiaki.R
import com.metallic.chiaki.common.Preferences
import com.metallic.chiaki.databinding.FragmentControlsBinding
import com.metallic.chiaki.lib.ControllerState
import io.reactivex.Observable
import io.reactivex.rxkotlin.Observables.combineLatest
import io.reactivex.subjects.BehaviorSubject
import io.reactivex.subjects.Subject

abstract class TouchControlsFragment : Fragment()
{
	protected var ownControllerState = ControllerState()
		set(value)
		{
			val diff = field != value
			field = value
			if(diff)
				ownControllerStateSubject.onNext(ownControllerState)
		}

	protected val ownControllerStateSubject: Subject<ControllerState>
			= BehaviorSubject.create<ControllerState>().also { it.onNext(ownControllerState) }

	// to delay attaching to the touchpadView until it's available
	protected val controllerStateProxy: Subject<Observable<ControllerState>>
			= BehaviorSubject.create<Observable<ControllerState>>().also { it.onNext(ownControllerStateSubject) }
	val controllerState: Observable<ControllerState> get() =
		controllerStateProxy.flatMap { it }

	var onScreenControlsEnabled: LiveData<Boolean>? = null

	/** A double tap beside the controls */
	var onBackgroundDoubleTap: (() -> Unit)? = null

	/** Fox Remote: in edit mode the buttons are dragged to move instead of pressed */
	open var editMode: Boolean = false

	/** Fox Remote: puts the controls back to their normal places, size and look */
	open fun resetLayout() {}

	/** Fox Remote: applies the saved layout again, e.g. after loading a profile */
	open fun reloadLayout() {}
}

class DefaultTouchControlsFragment : TouchControlsFragment()
{
	private var _binding: FragmentControlsBinding? = null
	private val binding get() = _binding!!

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
		FragmentControlsBinding.inflate(inflater, container, false).let {
			_binding = it
			controllerStateProxy.onNext(
				combineLatest(ownControllerStateSubject, binding.touchpadView.controllerState) { a, b -> a or b }
			)
			it.root
		}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?)
	{
		super.onViewCreated(view, savedInstanceState)
		binding.controlsBackgroundView.onDoubleTap = { onBackgroundDoubleTap?.invoke() }
		binding.dpadView.stateChangeCallback = this::dpadStateChanged
		binding.crossButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_CROSS)
		binding.moonButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_MOON)
		binding.pyramidButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_PYRAMID)
		binding.boxButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_BOX)
		binding.l1ButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_L1)
		binding.r1ButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_R1)
		binding.l3ButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_L3)
		binding.r3ButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_R3)
		binding.optionsButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_OPTIONS)
		binding.shareButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_SHARE)
		binding.psButtonView.buttonPressedCallback = buttonStateChanged(ControllerState.BUTTON_PS)

		binding.l2ButtonView.buttonPressedCallback = { ownControllerState = ownControllerState.copy().apply { l2State = if(it) 255U else 0U } }
		binding.r2ButtonView.buttonPressedCallback = { ownControllerState = ownControllerState.copy().apply { r2State = if(it) 255U else 0U } }

		val quantizeStick = { f: Float ->
			(Short.MAX_VALUE * f).toInt().toShort()
		}

		binding.leftAnalogStickView.stateChangedCallback = { ownControllerState = ownControllerState.copy().apply {
			leftX = quantizeStick(it.x)
			leftY = quantizeStick(it.y)
		}}

		binding.rightAnalogStickView.stateChangedCallback = { ownControllerState = ownControllerState.copy().apply {
			rightX = quantizeStick(it.x)
			rightY = quantizeStick(it.y)
		}}

		onScreenControlsEnabled?.observe(viewLifecycleOwner, Observer {
			view.visibility = if(it) View.VISIBLE else View.GONE
		})

		applyCustomization()
	}

	// Fox Remote: the controls the user can move; the fixed-size ones can also be scaled
	private fun movableViews(): Map<String, View> = mapOf(
		"dpad" to binding.dpadView,
		"face" to binding.faceButtonsLayout,
		"lstick" to binding.leftAnalogStickView,
		"rstick" to binding.rightAnalogStickView,
		"touchpad" to binding.touchpadView,
		"l1" to binding.l1ButtonView, "l2" to binding.l2ButtonView,
		"r1" to binding.r1ButtonView, "r2" to binding.r2ButtonView,
		"l3" to binding.l3ButtonView, "r3" to binding.r3ButtonView,
		"ps" to binding.psButtonView, "options" to binding.optionsButtonView,
		"share" to binding.shareButtonView
	)
	private val scalableIds = setOf("dpad", "face", "l1", "l2", "r1", "r2", "l3", "r3", "ps", "options", "share")

	/** Applies the saved size, look and positions of the controls */
	private fun applyCustomization()
	{
		val prefs = Preferences(requireContext())
		val scale = prefs.controlsScale
		binding.root.alpha = prefs.controlsAlpha
		for((id, v) in movableViews())
		{
			val (x, y) = prefs.controlOffset(id)
			v.translationX = x
			v.translationY = y
			val s = if(id in scalableIds) scale else 1f
			v.scaleX = s
			v.scaleY = s
		}
	}

	override var editMode: Boolean = false
		set(value)
		{
			field = value
			val binding = _binding ?: return
			val prefs = Preferences(requireContext())
			for((id, v) in movableViews())
				v.setOnTouchListener(if(value) dragListener(prefs, id) else null)
			binding.editHintView.visibility = if(value) View.VISIBLE else View.GONE
		}

	private fun dragListener(prefs: Preferences, id: String) = View.OnTouchListener { v, event ->
		when(event.actionMasked)
		{
			MotionEvent.ACTION_DOWN ->
			{
				v.setTag(R.id.tag_drag_start_x, event.rawX - v.translationX)
				v.setTag(R.id.tag_drag_start_y, event.rawY - v.translationY)
			}
			MotionEvent.ACTION_MOVE ->
			{
				val sx = v.getTag(R.id.tag_drag_start_x) as? Float ?: return@OnTouchListener true
				val sy = v.getTag(R.id.tag_drag_start_y) as? Float ?: return@OnTouchListener true
				v.translationX = event.rawX - sx
				v.translationY = event.rawY - sy
			}
			MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
				prefs.setControlOffset(id, v.translationX, v.translationY)
		}
		true
	}

	override fun resetLayout()
	{
		Preferences(requireContext()).resetControlsLayout()
		applyCustomization()
	}

	override fun reloadLayout()
	{
		if(_binding != null)
			applyCustomization()
	}

	private fun dpadStateChanged(direction: DPadView.Direction?)
	{
		ownControllerState = ownControllerState.copy().apply {
			buttons = ((buttons
						and ControllerState.BUTTON_DPAD_LEFT.inv()
						and ControllerState.BUTTON_DPAD_RIGHT.inv()
						and ControllerState.BUTTON_DPAD_UP.inv()
						and ControllerState.BUTTON_DPAD_DOWN.inv())
					or when(direction)
					{
						DPadView.Direction.UP -> ControllerState.BUTTON_DPAD_UP
						DPadView.Direction.DOWN -> ControllerState.BUTTON_DPAD_DOWN
						DPadView.Direction.LEFT -> ControllerState.BUTTON_DPAD_LEFT
						DPadView.Direction.RIGHT -> ControllerState.BUTTON_DPAD_RIGHT
						DPadView.Direction.LEFT_UP -> ControllerState.BUTTON_DPAD_LEFT or ControllerState.BUTTON_DPAD_UP
						DPadView.Direction.LEFT_DOWN -> ControllerState.BUTTON_DPAD_LEFT or ControllerState.BUTTON_DPAD_DOWN
						DPadView.Direction.RIGHT_UP -> ControllerState.BUTTON_DPAD_RIGHT or ControllerState.BUTTON_DPAD_UP
						DPadView.Direction.RIGHT_DOWN -> ControllerState.BUTTON_DPAD_RIGHT or ControllerState.BUTTON_DPAD_DOWN
						null -> 0U
					})
		}
	}

	private fun buttonStateChanged(buttonMask: UInt) = { pressed: Boolean ->
		ownControllerState = ownControllerState.copy().apply {
			buttons =
				if(pressed)
					buttons or buttonMask
				else
					buttons and buttonMask.inv()

		}
	}
}