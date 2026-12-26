package com.nsj.workcalendar.guard.ui

import android.graphics.Color
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.nsj.workcalendar.guard.R
import com.nsj.workcalendar.guard.databinding.DialogOptionPickerBinding
import com.nsj.workcalendar.guard.databinding.ItemOptionPickerBinding

/**
 * 全应用统一的现代圆角单选底部抽屉选择器，用于替代系统原生 Spinner 下拉菜单。
 */
object ModernOptionPicker {

    /**
     * 展示单选底部抽屉，点击任意选项后立即关闭并回调所选索引。
     */
    fun show(
        activity: ComponentActivity,
        title: String,
        options: List<String>,
        selectedIndex: Int,
        onSelected: (Int) -> Unit
    ) {
        if (options.isEmpty() || activity.isFinishing || activity.isDestroyed) return

        val sheet = BottomSheetDialog(activity, R.style.ThemeOverlay_NSJ_BottomSheetDialog)
        val inflater = LayoutInflater.from(activity)
        val binding = DialogOptionPickerBinding.inflate(inflater)

        binding.tvPickerTitle.text = title
        binding.btnPickerClose.setOnClickListener { sheet.dismiss() }

        val selectedTextColor = ContextCompat.getColor(activity, R.color.brand_primary)
        val normalTextColor = ContextCompat.getColor(activity, R.color.text_primary)

        options.forEachIndexed { index, label ->
            val itemBinding = ItemOptionPickerBinding.inflate(
                inflater,
                binding.pickerOptionsContainer,
                false
            )
            val isSelected = index == selectedIndex
            itemBinding.tvOptionLabel.text = label
            itemBinding.tvOptionLabel.setTextColor(if (isSelected) selectedTextColor else normalTextColor)
            itemBinding.tvOptionLabel.setTypeface(
                null,
                if (isSelected) Typeface.BOLD else Typeface.NORMAL
            )
            itemBinding.optionItemRoot.setBackgroundResource(
                if (isSelected) R.drawable.bg_tile_primary else R.drawable.bg_tile_surface
            )
            itemBinding.tvOptionCheck.visibility = if (isSelected) View.VISIBLE else View.GONE

            itemBinding.optionItemRoot.setOnClickListener {
                sheet.dismiss()
                onSelected(index)
            }
            binding.pickerOptionsContainer.addView(itemBinding.root)
        }

        val baseBottomPad = binding.root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            view.setPadding(
                view.paddingLeft,
                view.paddingTop,
                view.paddingRight,
                baseBottomPad + navBars.bottom
            )
            insets
        }

        sheet.setContentView(binding.root)
        sheet.setOnShowListener {
            val bottomSheet = sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            if (bottomSheet != null) {
                bottomSheet.setBackgroundColor(Color.TRANSPARENT)
                val behavior = BottomSheetBehavior.from(bottomSheet)
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }
        sheet.show()
    }
}
