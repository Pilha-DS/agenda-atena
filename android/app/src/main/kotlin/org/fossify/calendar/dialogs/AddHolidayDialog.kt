package org.fossify.calendar.dialogs

import android.app.DatePickerDialog
import androidx.appcompat.app.AlertDialog
import org.fossify.calendar.R
import org.fossify.calendar.activities.SimpleActivity
import org.fossify.calendar.databinding.DialogAddHolidayBinding
import org.fossify.calendar.helpers.Formatter
import org.fossify.calendar.helpers.HolidayHelper
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.getDatePickerDialogTheme
import org.fossify.commons.extensions.hideKeyboard
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.showKeyboard
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.value
import org.fossify.commons.extensions.viewBinding
import org.joda.time.DateTime

/**
 * The day the holiday belongs to, prefilled with the day selected in the
 * calendar, and a name. Nothing else: a holiday has no time or reminder.
 */
class AddHolidayDialog(
    private val activity: SimpleActivity,
    initialDayCode: String,
    private val onSaved: () -> Unit
) {
    private val binding by activity.viewBinding(DialogAddHolidayBinding::inflate)
    private var dayCode = initialDayCode

    init {
        updateDateLabel()
        binding.dialogAddHolidayDate.setOnClickListener { showDatePicker() }

        activity.getAlertDialogBuilder()
            .setPositiveButton(org.fossify.commons.R.string.ok, null)
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .apply {
                activity.setupDialogStuff(binding.root, this, R.string.add_holiday) { alertDialog ->
                    alertDialog.showKeyboard(binding.dialogAddHolidayName)
                    alertDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        confirm(alertDialog)
                    }
                }
            }
    }

    private fun confirm(dialog: AlertDialog) {
        val name = binding.dialogAddHolidayName.value.trim()
        if (name.isEmpty()) {
            activity.toast(R.string.holiday_name_required)
            return
        }
        dialog.dismiss()
        activity.hideKeyboard()
        HolidayHelper(activity).addManualHoliday(name, dayCode)
        onSaved()
    }

    private fun showDatePicker() {
        val dateTime = Formatter.getDateTimeFromCode(dayCode)
        val picker = DatePickerDialog(
            activity,
            activity.getDatePickerDialogTheme(),
            { _, year, month, day ->
                dayCode = DateTime(year, month + 1, day, 0, 0).toString(Formatter.DAYCODE_PATTERN)
                updateDateLabel()
            },
            dateTime.year,
            dateTime.monthOfYear - 1,
            dateTime.dayOfMonth
        )
        picker.show()
    }

    private fun updateDateLabel() {
        binding.dialogAddHolidayDate.text =
            activity.getString(R.string.holiday_date_value, Formatter.getDateFromCode(activity, dayCode, false))
    }
}
