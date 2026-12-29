import React, { useState, useMemo } from 'react';
import { ChevronLeft, ChevronRight, Download, Calendar as CalendarIcon, Bell } from 'lucide-react';

/** Parse any maturity value to a local YYYY-MM-DD key (no UTC timezone shift). */
function toDateKey(value) {
  if (value == null || value === '') return null;

  if (typeof value === 'string') {
    const isoMatch = value.match(/^(\d{4})-(\d{2})-(\d{2})/);
    if (isoMatch) {
      return `${isoMatch[1]}-${isoMatch[2]}-${isoMatch[3]}`;
    }
  }

  const date = value instanceof Date ? value : new Date(value);
  if (Number.isNaN(date.getTime())) return null;

  return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`;
}

function buildDateKey(year, monthIndex, day) {
  return `${year}-${String(monthIndex + 1).padStart(2, '0')}-${String(day).padStart(2, '0')}`;
}

const MaturityCalendar = ({ assets = [] }) => {
  const [currentDate, setCurrentDate] = useState(new Date());
  const [selectedDate, setSelectedDate] = useState(null);

  const maturityDates = useMemo(() => {
    const datesMap = new Map();

    assets.forEach((asset) => {
      const maturityDateValue = asset.maturityDate || asset.maturity_date || asset.maturity;
      const dateKey = toDateKey(maturityDateValue);
      if (!dateKey) return;

      if (!datesMap.has(dateKey)) {
        datesMap.set(dateKey, []);
      }

      datesMap.get(dateKey).push({
        name: asset.name || asset.bankName || 'Unknown',
        category: asset.category || 'FD',
        actual: asset.actual || asset.currentBalance || 0,
        interestRate: asset.interestRate || asset.interest_rate || 0,
      });
    });

    return datesMap;
  }, [assets]);

  const upcomingMaturities = useMemo(() => {
    const today = new Date();
    today.setHours(0, 0, 0, 0);
    const thirtyDaysLater = new Date(today);
    thirtyDaysLater.setDate(today.getDate() + 30);

    const upcoming = [];

    maturityDates.forEach((items, dateStr) => {
      const [y, m, d] = dateStr.split('-').map(Number);
      const date = new Date(y, m - 1, d);
      if (date >= today && date <= thirtyDaysLater) {
        upcoming.push({ date, dateStr, items });
      }
    });

    return upcoming.sort((a, b) => a.date - b.date);
  }, [maturityDates]);

  const formatCurrency = (value) => {
    return new Intl.NumberFormat('en-IN', {
      style: 'currency',
      currency: 'INR',
      minimumFractionDigits: 0,
    }).format(value);
  };

  const formatDate = (year, monthIndex, day) => {
    return new Date(year, monthIndex, day).toLocaleDateString('en-IN', {
      day: 'numeric',
      month: 'short',
      year: 'numeric',
    });
  };

  const getDaysInMonth = (date) => new Date(date.getFullYear(), date.getMonth() + 1, 0).getDate();

  const getFirstDayOfMonth = (date) => new Date(date.getFullYear(), date.getMonth(), 1).getDay();

  const navigateMonth = (direction) => {
    setCurrentDate((prev) => {
      const newDate = new Date(prev);
      if (direction === 'prev') {
        newDate.setMonth(prev.getMonth() - 1);
      } else {
        newDate.setMonth(prev.getMonth() + 1);
      }
      return newDate;
    });
  };

  const isToday = (day) => {
    const today = new Date();
    return (
      day === today.getDate() &&
      currentDate.getMonth() === today.getMonth() &&
      currentDate.getFullYear() === today.getFullYear()
    );
  };

  const isMaturityDate = (day) => {
    const dateStr = buildDateKey(currentDate.getFullYear(), currentDate.getMonth(), day);
    return maturityDates.has(dateStr);
  };

  const getMaturityItems = (day) => {
    const dateStr = buildDateKey(currentDate.getFullYear(), currentDate.getMonth(), day);
    return maturityDates.get(dateStr) || [];
  };

  const selectDay = (day) => {
    const items = getMaturityItems(day);
    if (!items.length) return;

    setSelectedDate({
      day,
      month: currentDate.getMonth(),
      year: currentDate.getFullYear(),
      items,
    });
  };

  const generateICalFile = () => {
    let icalContent = 'BEGIN:VCALENDAR\n';
    icalContent += 'VERSION:2.0\n';
    icalContent += 'PRODID:-//DIY Tools//Maturity Calendar//EN\n';
    icalContent += 'CALSCALE:GREGORIAN\n';
    icalContent += 'METHOD:PUBLISH\n';

    maturityDates.forEach((items, dateStr) => {
      items.forEach((item, index) => {
        const [y, m, d] = dateStr.split('-').map(Number);
        const date = new Date(y, m - 1, d);
        const startDate = date.toISOString().replace(/[-:]/g, '').split('.')[0] + 'Z';
        const endDate = new Date(date);
        endDate.setDate(endDate.getDate() + 1);
        const endDateStr = endDate.toISOString().replace(/[-:]/g, '').split('.')[0] + 'Z';

        const uid = `maturity-${dateStr}-${index}-${Date.now()}@diy-tools`;
        const summary = `${item.name} Maturity - ${item.category}`;
        const description = `Maturity Date: ${formatDate(y, m - 1, d)}\\nCategory: ${item.category}\\nAmount: ${formatCurrency(item.actual)}${item.interestRate ? `\\nInterest Rate: ${item.interestRate}%` : ''}`;

        icalContent += 'BEGIN:VEVENT\n';
        icalContent += `UID:${uid}\n`;
        icalContent += `DTSTART:${startDate}\n`;
        icalContent += `DTEND:${endDateStr}\n`;
        icalContent += `SUMMARY:${summary}\n`;
        icalContent += `DESCRIPTION:${description}\n`;
        icalContent += 'STATUS:CONFIRMED\n';
        icalContent += 'SEQUENCE:0\n';
        icalContent += 'END:VEVENT\n';
      });
    });

    icalContent += 'END:VCALENDAR\n';

    const blob = new Blob([icalContent], { type: 'text/calendar;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = 'maturity-dates.ics';
    document.body.appendChild(link);
    link.click();
    document.body.removeChild(link);
    URL.revokeObjectURL(url);
  };

  const daysInMonth = getDaysInMonth(currentDate);
  const firstDay = getFirstDayOfMonth(currentDate);
  const monthName = currentDate.toLocaleDateString('en-IN', { month: 'long', year: 'numeric' });

  const days = [];
  for (let i = 0; i < firstDay; i++) {
    days.push(null);
  }
  for (let day = 1; day <= daysInMonth; day++) {
    days.push(day);
  }

  const weekDays = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];

  return (
    <div className="maturity-calendar flex flex-col gap-3 h-full">
      <div className="mc-card">
        <div className="flex items-center justify-between mb-3">
          <h3 className="mc-title">
            <CalendarIcon size={16} className="text-blue-500" />
            <span>{monthName}</span>
          </h3>
          <button
            onClick={generateICalFile}
            className="mc-export-btn"
            title="Download calendar file (iCal format)"
            type="button"
          >
            <Download size={12} />
            <span>iCal</span>
          </button>
        </div>

        <div className="flex items-center justify-between mb-2">
          <button
            onClick={() => navigateMonth('prev')}
            className="mc-nav-btn"
            type="button"
            aria-label="Previous month"
          >
            <ChevronLeft size={16} />
          </button>
          <span className="text-xs font-semibold" style={{ color: 'var(--tool-text-muted)' }}>
            {maturityDates.size} date{maturityDates.size === 1 ? '' : 's'} tracked
          </span>
          <button
            onClick={() => navigateMonth('next')}
            className="mc-nav-btn"
            type="button"
            aria-label="Next month"
          >
            <ChevronRight size={16} />
          </button>
        </div>

        <div className="grid grid-cols-7 gap-1">
          {weekDays.map((day) => (
            <div key={day} className="mc-weekday">
              {day.substring(0, 1)}
            </div>
          ))}

          {days.map((day, index) => {
            if (day === null) {
              return <div key={`empty-${index}`} className="aspect-square p-1" />;
            }

            const hasMaturity = isMaturityDate(day);
            const isCurrentDay = isToday(day);
            const maturityItems = getMaturityItems(day);
            const dayClasses = [
              'maturity-calendar__day',
              'aspect-square p-1 rounded cursor-pointer transition-all flex items-center justify-center text-xs',
              isCurrentDay ? 'maturity-calendar__day--today' : '',
              hasMaturity ? 'maturity-calendar__day--event' : '',
            ]
              .filter(Boolean)
              .join(' ');

            return (
              <div
                key={day}
                role="button"
                tabIndex={0}
                onClick={() => selectDay(day)}
                onKeyDown={(e) => {
                  if (e.key === 'Enter' || e.key === ' ') {
                    e.preventDefault();
                    selectDay(day);
                  }
                }}
                className={dayClasses}
                data-maturity={hasMaturity ? 'true' : 'false'}
                title={hasMaturity ? `${maturityItems.length} maturity event(s)` : undefined}
                aria-label={
                  hasMaturity
                    ? `${day} ${monthName}, ${maturityItems.length} maturity event(s)`
                    : `${day} ${monthName}`
                }
              >
                <div className="flex flex-col items-center justify-center w-full h-full">
                  <span className="maturity-calendar__day-number">{day}</span>
                  {hasMaturity && (
                    <>
                      <div className="maturity-calendar__event-dot" aria-hidden="true" />
                      {maturityItems.length > 1 && (
                        <span className="maturity-calendar__event-count">{maturityItems.length}</span>
                      )}
                    </>
                  )}
                </div>
              </div>
            );
          })}
        </div>

        <div className="maturity-calendar__legend">
          <span className="maturity-calendar__legend-item">
            <span className="maturity-calendar__legend-swatch maturity-calendar__legend-swatch--event" />
            Maturity date
          </span>
          <span className="maturity-calendar__legend-item">
            <span className="maturity-calendar__legend-swatch maturity-calendar__legend-swatch--today" />
            Today
          </span>
        </div>

        {selectedDate && (
          <div className="mc-selected-panel">
            <div className="flex items-center justify-between mb-1">
              <h5 className="text-xs font-bold" style={{ color: 'var(--tool-text)' }}>
                {formatDate(selectedDate.year, selectedDate.month, selectedDate.day)}
              </h5>
              <button
                onClick={() => setSelectedDate(null)}
                className="text-base font-bold leading-none px-1"
                style={{ color: 'var(--tool-text-secondary)' }}
                type="button"
                aria-label="Close details"
              >
                ×
              </button>
            </div>
            <div className="space-y-1">
              {selectedDate.items.map((item, idx) => (
                <div key={idx} className="text-xs">
                  <div className="font-semibold" style={{ color: 'var(--tool-text)' }}>{item.name}</div>
                  <div className="text-xs" style={{ color: 'var(--tool-text-secondary)' }}>
                    {item.category} • {formatCurrency(item.actual)}
                    {item.interestRate > 0 && ` • ${item.interestRate}%`}
                  </div>
                </div>
              ))}
            </div>
          </div>
        )}
      </div>

      {upcomingMaturities.length > 0 && (
        <div className="mc-card">
          <h3 className="mc-title mb-2" style={{ fontSize: '0.82rem' }}>
            <Bell size={14} className="text-amber-500" />
            <span>Upcoming (30 days)</span>
          </h3>
          <div className="space-y-1.5 max-h-48 overflow-y-auto">
            {upcomingMaturities.map((maturity, idx) => {
              const daysUntil = Math.ceil((maturity.date - new Date()) / (1000 * 60 * 60 * 24));
              const isUrgent = daysUntil <= 7;

              return (
                <div
                  key={idx}
                  className={`mc-upcoming-item ${isUrgent ? 'is-urgent' : 'is-soon'}`}
                >
                  <div className="flex items-center justify-between mb-0.5">
                    <span className="font-bold" style={{ color: isUrgent ? 'var(--tool-negative)' : 'var(--tool-warning)' }}>
                      {maturity.date.toLocaleDateString('en-IN', {
                        day: 'numeric',
                        month: 'short',
                        year: 'numeric',
                      })}
                    </span>
                    <span
                      className="text-[11px] font-bold px-1.5 py-0.5 rounded"
                      style={{
                        background: isUrgent ? 'var(--tool-negative-bg)' : 'var(--tool-warning-bg)',
                        color: isUrgent ? 'var(--tool-negative)' : 'var(--tool-warning)',
                      }}
                    >
                      {daysUntil <= 0 ? 'Today' : daysUntil === 1 ? 'Tmrw' : `${daysUntil}d`}
                    </span>
                  </div>
                  {maturity.items.map((item, itemIdx) => (
                    <div key={itemIdx} className="text-xs mt-1 pt-1" style={{ borderTop: '1px solid var(--tool-border)' }}>
                      <div className="font-semibold" style={{ color: 'var(--tool-text)' }}>{item.name}</div>
                      <div className="text-xs" style={{ color: 'var(--tool-text-secondary)' }}>
                        {item.category} • {formatCurrency(item.actual)}
                      </div>
                    </div>
                  ))}
                </div>
              );
            })}
          </div>
        </div>
      )}
    </div>
  );
};

export default MaturityCalendar;
