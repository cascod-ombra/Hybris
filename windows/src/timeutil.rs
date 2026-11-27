//! Date di calendario nel fuso del PC (con l'ora legale giusta per ogni giorno) senza crate esterni:
//! conversioni tramite SystemTimeToTzSpecificLocalTime / TzSpecificLocalTimeToSystemTime.

use std::time::{SystemTime, UNIX_EPOCH};

pub fn now_ms() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

const DAY_MS: i64 = 86_400_000;

#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct Date {
    pub y: i32,
    pub m: u32,
    pub d: u32,
}

/// Giorni dal 1970-01-01 (algoritmo di Howard Hinnant).
fn days_from_civil(y: i32, m: u32, d: u32) -> i64 {
    let y = if m <= 2 { y - 1 } else { y } as i64;
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = y - era * 400;
    let mp = (m as i64 + 9) % 12;
    let doy = (153 * mp + 2) / 5 + d as i64 - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

fn civil_from_days(z: i64) -> (i32, u32, u32) {
    let z = z + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    ((if m <= 2 { y + 1 } else { y }) as i32, m, d)
}

impl Date {
    pub fn new(y: i32, m: u32, d: u32) -> Date {
        Date { y, m, d }
    }
    pub fn days(self) -> i64 {
        days_from_civil(self.y, self.m, self.d)
    }
    pub fn from_days(n: i64) -> Date {
        let (y, m, d) = civil_from_days(n);
        Date { y, m, d }
    }
    pub fn plus_days(self, n: i64) -> Date {
        Date::from_days(self.days() + n)
    }
    /// 0 = lunedì … 6 = domenica.
    pub fn weekday(self) -> u32 {
        (self.days() + 3).rem_euclid(7) as u32
    }
    /// Solo per date al primo del mese (come plusMonths su un giorno 1).
    pub fn plus_months(self, n: i32) -> Date {
        let total = self.y * 12 + (self.m as i32 - 1) + n;
        Date { y: total.div_euclid(12), m: (total.rem_euclid(12) + 1) as u32, d: self.d.min(28) }
    }
    pub fn iso(self) -> String {
        format!("{:04}-{:02}-{:02}", self.y, self.m, self.d)
    }
}

const MONTHS: [&str; 12] = ["gennaio", "febbraio", "marzo", "aprile", "maggio", "giugno", "luglio", "agosto", "settembre", "ottobre", "novembre", "dicembre"];
const MONTHS_SHORT: [&str; 12] = ["gen", "feb", "mar", "apr", "mag", "giu", "lug", "ago", "set", "ott", "nov", "dic"];
pub const WEEKDAYS_SHORT: [&str; 7] = ["lun", "mar", "mer", "gio", "ven", "sab", "dom"];

pub fn month_name(m: u32) -> &'static str {
    MONTHS[(m as usize).clamp(1, 12) - 1]
}

/// "3 nov"
pub fn day_month(d: Date) -> String {
    format!("{} {}", d.d, MONTHS_SHORT[(d.m as usize).clamp(1, 12) - 1])
}

#[repr(C)]
#[derive(Default, Clone, Copy)]
struct SystemTime16 {
    year: u16,
    month: u16,
    day_of_week: u16,
    day: u16,
    hour: u16,
    minute: u16,
    second: u16,
    ms: u16,
}

#[cfg(windows)]
#[link(name = "kernel32")]
unsafe extern "system" {
    fn SystemTimeToTzSpecificLocalTime(tz: *const std::ffi::c_void, utc: *const SystemTime16, local: *mut SystemTime16) -> i32;
    fn TzSpecificLocalTimeToSystemTime(tz: *const std::ffi::c_void, local: *const SystemTime16, utc: *mut SystemTime16) -> i32;
}

fn to_st(ms: i64) -> SystemTime16 {
    let days = ms.div_euclid(DAY_MS);
    let rem = ms.rem_euclid(DAY_MS);
    let (y, m, d) = civil_from_days(days);
    SystemTime16 {
        year: y.clamp(1601, 30_000) as u16,
        month: m as u16,
        day_of_week: 0,
        day: d as u16,
        hour: (rem / 3_600_000) as u16,
        minute: (rem / 60_000 % 60) as u16,
        second: (rem / 1000 % 60) as u16,
        ms: (rem % 1000) as u16,
    }
}

fn from_st(s: &SystemTime16) -> i64 {
    days_from_civil(s.year as i32, s.month as u32, s.day as u32) * DAY_MS + s.hour as i64 * 3_600_000 + s.minute as i64 * 60_000 + s.second as i64 * 1000 + s.ms as i64
}

/// Ora locale "da muro" in millisecondi (UTC + scostamento del fuso in quell'istante).
pub fn local_wall_ms(utc_ms: i64) -> i64 {
    #[cfg(windows)]
    {
        let utc = to_st(utc_ms);
        let mut local = SystemTime16::default();
        // SAFETY: strutture valide sullo stack, fuso NULL = quello del sistema.
        if unsafe { SystemTimeToTzSpecificLocalTime(std::ptr::null(), &utc, &mut local) } != 0 {
            return from_st(&local);
        }
    }
    utc_ms
}

/// Istante UTC della mezzanotte locale di quel giorno.
pub fn local_midnight_ms(d: Date) -> i64 {
    let wall = d.days() * DAY_MS;
    #[cfg(windows)]
    {
        let local = to_st(wall);
        let mut utc = SystemTime16::default();
        // SAFETY: come sopra.
        if unsafe { TzSpecificLocalTimeToSystemTime(std::ptr::null(), &local, &mut utc) } != 0 {
            return from_st(&utc);
        }
    }
    wall
}

pub fn local_date(utc_ms: i64) -> Date {
    Date::from_days(local_wall_ms(utc_ms).div_euclid(DAY_MS))
}

pub fn local_hour(utc_ms: i64) -> u32 {
    (local_wall_ms(utc_ms).rem_euclid(DAY_MS) / 3_600_000) as u32
}

pub fn today() -> Date {
    local_date(now_ms())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn civil_roundtrip_and_weekday() {
        assert_eq!(Date::new(1970, 1, 1).days(), 0);
        assert_eq!(Date::from_days(Date::new(2024, 2, 29).days()), Date::new(2024, 2, 29));
        assert_eq!(Date::new(2024, 2, 28).plus_days(1), Date::new(2024, 2, 29));
        assert_eq!(Date::new(2026, 11, 27).weekday(), 4, "venerdì");
        assert_eq!(Date::new(2026, 11, 23).weekday(), 0, "lunedì");
        assert_eq!(Date::new(2026, 1, 1).plus_months(-1), Date::new(2025, 12, 1));
        assert_eq!(Date::new(2026, 12, 1).plus_months(1), Date::new(2027, 1, 1));
        assert_eq!(day_month(Date::new(2026, 3, 9)), "9 mar");
    }

    #[test]
    fn local_conversions_are_consistent() {
        // Qualunque fuso abbia il PC: mezzanotte locale → data locale è lo stesso giorno, ora 0.
        for d in [Date::new(2026, 3, 29), Date::new(2026, 10, 25), Date::new(2026, 7, 1), Date::new(2026, 1, 15)] {
            let m = local_midnight_ms(d);
            assert_eq!(local_date(m), d);
            assert_eq!(local_hour(m), 0);
            assert_eq!(local_date(m - 1), d.plus_days(-1));
        }
    }
}
