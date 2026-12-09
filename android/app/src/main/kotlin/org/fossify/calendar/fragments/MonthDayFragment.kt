package org.fossify.calendar.fragments

import android.content.Context
import android.content.res.Resources
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import org.fossify.calendar.R
import org.fossify.calendar.activities.MainActivity
import org.fossify.calendar.activities.SimpleActivity
import org.fossify.calendar.adapters.EventListAdapter
import org.fossify.calendar.databinding.FragmentMonthDayBinding
import org.fossify.calendar.databinding.TopNavigationBinding
import org.fossify.calendar.dialogs.AddHolidayDialog
import org.fossify.calendar.extensions.*import org.fossify.calendar.helpers.Config
import org.fossify.calendar.helpers.DAY_CODE
import org.fossify.calendar.helpers.Formatter
import org.fossify.calendar.helpers.Formatter.YEAR_PATTERN
import org.fossify.calendar.helpers.MonthlyCalendarImpl
import org.fossify.calendar.interfaces.MonthlyCalendar
import org.fossify.calendar.interfaces.NavigationListener
import org.fossify.calendar.models.DayMonthly
import org.fossify.calendar.models.Event
import org.fossify.calendar.models.ListEvent
import org.fossify.commons.extensions.applyColorFilter
import org.fossify.commons.extensions.areSystemAnimationsEnabled
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.interfaces.RefreshRecyclerViewListener
import org.joda.time.DateTime

class MonthDayFragment : Fragment(), MonthlyCalendar, RefreshRecyclerViewListener {
    private var mShowWeekNumbers = false
    private var mDayCode = ""
    private var mSelectedDayCode = ""
    private var mPackageName = ""
    private var mLastHash = 0L
    private var mCalendar: MonthlyCalendarImpl? = null
    private var mListEvents = ArrayList<Event>()

    var listener: NavigationListener? = null

    private lateinit var mRes: Resources
    private lateinit var binding: FragmentMonthDayBinding
    private lateinit var topNavigationBinding: TopNavigationBinding
    private lateinit var mConfig: Config

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        binding = FragmentMonthDayBinding.inflate(inflater, container, false)
        topNavigationBinding = TopNavigationBinding.bind(binding.root)
        mRes = resources
        mPackageName = requireActivity().packageName
        mDayCode = requireArguments().getString(DAY_CODE)!!
        mSelectedDayCode = initialSelectedDayCode(mDayCode)

        // Until the events arrive the label names the month; the selected day
        // replaces it as soon as the list below is filled.
        topNavigationBinding.topValue.apply {
            text = getMonthLabel(Formatter.getDateTimeFromCode(mDayCode))
            setOnClickListener {
                (activity as MainActivity).showGoToDateDialog()
            }
        }
        binding.monthDaySelectedDayLabel.text =
            Formatter.getDateFromCode(requireActivity(), mSelectedDayCode, false)

        mConfig = requireContext().config
        storeStateVariables()
        setupButtons()
        mCalendar = MonthlyCalendarImpl(this, requireContext())
        return binding.root
    }

    override fun onPause() {
        super.onPause()
        storeStateVariables()
    }

    override fun onResume() {
        super.onResume()
        if (mConfig.showWeekNumbers != mShowWeekNumbers) {
            mLastHash = -1L
        }

        mCalendar!!.apply {
            mTargetDate = Formatter.getDateTimeFromCode(mDayCode)
            getDays(false)    // prefill the screen asap, even if without events
        }

        storeStateVariables()
        updateCalendar()
    }

    private fun storeStateVariables() {
        mConfig.apply {
            mShowWeekNumbers = showWeekNumbers
        }
    }

    fun updateCalendar() {
        mCalendar?.updateMonthlyCalendar(Formatter.getDateTimeFromCode(mDayCode))
    }

    override fun updateMonthlyCalendar(context: Context, month: String, days: ArrayList<DayMonthly>, checkedEvents: Boolean, currTargetDate: DateTime) {
        val newHash = month.hashCode() + days.hashCode().toLong()
        if ((mLastHash != 0L && !checkedEvents) || mLastHash == newHash) {
            return
        }

        mLastHash = newHash

        activity?.runOnUiThread {
            topNavigationBinding.topValue.apply {
                text = month
                contentDescription = text

                if (activity != null) {
                    setTextColor(requireActivity().getProperTextColor())
                }
            }
            binding.monthDayViewWrapper.updateDays(days, false) {
                mSelectedDayCode = it.code
                // Keeps the highlight on the day the user tapped when the
                // month is redrawn by a later refresh.
                binding.monthDayViewWrapper.selectDay(it.code)
                updateVisibleEvents()
            }
            binding.monthDayViewWrapper.selectDay(mSelectedDayCode)
        }

        refreshItems()
    }

    private fun updateVisibleEvents() {
        if (activity == null) {
            return
        }

        val filtered = mListEvents.filter {
            if (mSelectedDayCode.isEmpty()) {
                val shownMonthDateTime = Formatter.getDateTimeFromCode(mDayCode)
                val startDateTime = Formatter.getDateTimeFromTS(it.startTS)
                shownMonthDateTime.year == startDateTime.year && shownMonthDateTime.monthOfYear == startDateTime.monthOfYear
            } else {
                val selectionDate = Formatter.getDateTimeFromCode(mSelectedDayCode).toLocalDate()
                val startDate = Formatter.getDateFromTS(it.startTS)
                val endDate = Formatter.getDateFromTS(it.endTS)
                selectionDate in startDate..endDate
            }
        }

        val listItems = requireActivity().getEventListItems(filtered, mSelectedDayCode.isEmpty(), false)
        if (mSelectedDayCode.isNotEmpty()) {
            binding.monthDaySelectedDayLabel.text = Formatter.getDateFromCode(requireActivity(), mSelectedDayCode, false)
        }

        activity?.runOnUiThread {
            if (activity != null) {
                binding.monthDayEventsList.beVisibleIf(listItems.isNotEmpty())
                binding.monthDayNoEventsPlaceholder.beVisibleIf(listItems.isEmpty())

                val currAdapter = binding.monthDayEventsList.adapter
                if (currAdapter == null) {
                    EventListAdapter(activity as SimpleActivity, listItems, true, this, binding.monthDayEventsList) {
                        if (it is ListEvent) {
                            activity?.editEvent(it)
                        }
                    }.apply {
                        binding.monthDayEventsList.adapter = this
                    }

                    if (requireContext().areSystemAnimationsEnabled) {
                        binding.monthDayEventsList.scheduleLayoutAnimation()
                    }
                } else {
                    (currAdapter as EventListAdapter).updateListItems(listItems)
                }
                updateCalendar()
            }
        }
    }

    private fun setupButtons() {
        val textColor = requireContext().getProperTextColor()
        binding.apply {
            monthDaySelectedDayLabel.setTextColor(textColor)
            monthDayNoEventsPlaceholder.setTextColor(textColor)
        }

        // Same wording as the desktop app: the plus, then the label.
        binding.monthDayNewEvent?.apply {
            text = "+  ${getString(R.string.new_event)}"
            setOnClickListener {
                (activity as? MainActivity)?.openNewEvent()
            }
        }

        binding.monthDayAddHoliday?.apply {
            setOnClickListener {
                val mainActivity = activity as? MainActivity ?: return@setOnClickListener
                AddHolidayDialog(
                    activity = mainActivity,
                    initialDayCode = mSelectedDayCode.ifEmpty { mDayCode },
                    onSaved = { updateCalendar() }
                )
            }
        }

        topNavigationBinding.apply {
            topLeftArrow.apply {
                applyColorFilter(textColor)
                background = null
                setOnClickListener { listener?.goLeft() }

                val pointerLeft = requireContext().getDrawable(org.fossify.commons.R.drawable.ic_chevron_left_vector)
                pointerLeft?.isAutoMirrored = true
                setImageDrawable(pointerLeft)
                contentDescription = getString(org.fossify.calendar.R.string.accessibility_previous_month)
            }

            topRightArrow.apply {
                applyColorFilter(textColor)
                background = null
                setOnClickListener { listener?.goRight() }

                val pointerRight = requireContext().getDrawable(org.fossify.commons.R.drawable.ic_chevron_right_vector)
                pointerRight?.isAutoMirrored = true
                setImageDrawable(pointerRight)
                contentDescription = getString(org.fossify.calendar.R.string.accessibility_next_month)
            }

            topValue.setTextColor(textColor)
        }
    }

    fun printCurrentView() {}

    fun getNewEventDayCode() = mSelectedDayCode.ifEmpty { null }

    private fun getMonthLabel(shownMonthDateTime: DateTime): String {
        var month = Formatter.getMonthName(requireActivity(), shownMonthDateTime.monthOfYear)
        val targetYear = shownMonthDateTime.toString(YEAR_PATTERN)
        if (targetYear != DateTime().toString(YEAR_PATTERN)) {
            month += " $targetYear"
        }
        return month
    }

    /**
     * The list under the grid is about one day, so a month opens with a day
     * already selected: today when the shown month contains it, the 1st
     * otherwise. Without this the label showed the month name and the list
     * mixed every event of the month.
     */
    private fun initialSelectedDayCode(monthCode: String): String {
        val shownMonth = Formatter.getDateTimeFromCode(monthCode)
        val today = DateTime()
        return if (shownMonth.year == today.year && shownMonth.monthOfYear == today.monthOfYear) {
            Formatter.getTodayCode()
        } else {
            shownMonth.withDayOfMonth(1).toString(Formatter.DAYCODE_PATTERN)
        }
    }

    override fun refreshItems() {
        val startDateTime = Formatter.getLocalDateTimeFromCode(mDayCode).minusWeeks(1)
        val endDateTime = startDateTime.plusWeeks(7)
        activity?.eventsHelper?.getEvents(startDateTime.seconds(), endDateTime.seconds()) { events ->
            mListEvents = events
            activity?.runOnUiThread {
                updateVisibleEvents()
            }
        }
    }
}
