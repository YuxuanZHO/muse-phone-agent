//! Wish machine （许愿机）: natural-language scheduled tasks for the on-device agent.
//!
//! A wish like "每天早上9点游戏签到" is parsed into a schedule, persisted in
//! `state/wishes.json`, and fired by a lightweight scheduler thread that delegates
//! to the local agent loop. Irreversible wishes need a first-run confirmation
//! before they can fire. A failed run retries once, then reports. Each run records
//! estimated pool credits (from model token usage) and saves a result screenshot
//! under `state/wish-results/`; reports append to `state/wish-reports.jsonl` and
//! the agent log so the private channel / Muse can surface them.

use serde_json::{Value, json};
use std::{
    path::PathBuf,
    sync::{Mutex, OnceLock},
};

use crate::mcp_client::state_dir;

#[derive(Clone, Debug)]
pub struct Wish {
    pub id: String,
    pub text: String,
    /// daily | weekly | interval | once
    pub kind: String,
    pub hour: u32,
    pub minute: u32,
    /// 0=Sunday..6=Saturday for weekly.
    pub weekday: Option<u32>,
    pub interval_minutes: Option<u64>,
    pub next_run_epoch: Option<i64>,
    pub enabled: bool,
    pub needs_confirmation: bool,
    pub last_status: Option<String>,
    pub last_summary: Option<String>,
    pub credits_used: f64,
}

impl Wish {
    pub fn schedule_label(&self) -> String {
        match self.kind.as_str() {
            "daily" => format!("每天 {:02}:{:02}", self.hour, self.minute),
            "weekly" => {
                let day = ["周日", "周一", "周二", "周三", "周四", "周五", "周六"]
                    [self.weekday.unwrap_or(1) as usize % 7];
                format!("每{day} {:02}:{:02}", self.hour, self.minute)
            }
            "interval" => format!("每 {} 分钟", self.interval_minutes.unwrap_or(60)),
            _ => "一次性".to_owned(),
        }
    }
    fn to_json(&self) -> Value {
        json!({
            "id": self.id, "text": self.text, "kind": self.kind,
            "hour": self.hour, "minute": self.minute, "weekday": self.weekday,
            "interval_minutes": self.interval_minutes,
            "next_run_epoch": self.next_run_epoch, "enabled": self.enabled,
            "needs_confirmation": self.needs_confirmation,
            "last_status": self.last_status, "last_summary": self.last_summary,
            "credits_used": self.credits_used,
        })
    }
    fn from_json(value: &Value) -> Option<Wish> {
        Some(Wish {
            id: value.get("id")?.as_str()?.to_owned(),
            text: value.get("text")?.as_str()?.to_owned(),
            kind: value.get("kind")?.as_str()?.to_owned(),
            hour: value.get("hour").and_then(Value::as_u64).unwrap_or(9) as u32,
            minute: value.get("minute").and_then(Value::as_u64).unwrap_or(0) as u32,
            weekday: value
                .get("weekday")
                .and_then(Value::as_u64)
                .map(|d| d as u32),
            interval_minutes: value.get("interval_minutes").and_then(Value::as_u64),
            next_run_epoch: value.get("next_run_epoch").and_then(Value::as_i64),
            enabled: value.get("enabled").and_then(Value::as_bool).unwrap_or(true),
            needs_confirmation: value
                .get("needs_confirmation")
                .and_then(Value::as_bool)
                .unwrap_or(false),
            last_status: value
                .get("last_status")
                .and_then(Value::as_str)
                .map(ToOwned::to_owned),
            last_summary: value
                .get("last_summary")
                .and_then(Value::as_str)
                .map(ToOwned::to_owned),
            credits_used: value
                .get("credits_used")
                .and_then(Value::as_f64)
                .unwrap_or(0.0),
        })
    }
}

fn store() -> &'static Mutex<Vec<Wish>> {
    static WISHES: OnceLock<Mutex<Vec<Wish>>> = OnceLock::new();
    WISHES.get_or_init(|| Mutex::new(load_from_disk()))
}

fn wishes_path() -> PathBuf {
    state_dir().join("wishes.json")
}

fn load_from_disk() -> Vec<Wish> {
    let Ok(text) = std::fs::read_to_string(wishes_path()) else {
        return Vec::new();
    };
    serde_json::from_str::<Value>(&text)
        .ok()
        .and_then(|v| v.as_array().cloned())
        .map(|items| items.iter().filter_map(Wish::from_json).collect())
        .unwrap_or_default()
}

fn persist(wishes: &[Wish]) {
    let value = Value::Array(wishes.iter().map(Wish::to_json).collect());
    let _ = std::fs::create_dir_all(state_dir());
    let _ = std::fs::write(wishes_path(), value.to_string());
}

const IRREVERSIBLE: [&str; 10] = [
    "发送", "支付", "付款", "转账", "删除", "购买", "下单", "发布", "发朋友圈", "提现",
];

fn chinese_number(text: &str) -> Option<u32> {
    let map = [
        ("零", 0), ("一", 1), ("二", 2), ("两", 2), ("三", 3), ("四", 4), ("五", 5),
        ("六", 6), ("七", 7), ("八", 8), ("九", 9), ("十", 10),
    ];
    if let Some(rest) = text.strip_prefix("十") {
        if rest.is_empty() {
            return Some(10);
        }
        return map.iter().find(|(k, _)| *k == rest).map(|(_, v)| 10 + v);
    }
    if let Some((tens, ones)) = text.split_once('十') {
        let t = map.iter().find(|(k, _)| *k == tens).map(|(_, v)| *v)?;
        let o = if ones.is_empty() {
            0
        } else {
            map.iter().find(|(k, _)| *k == ones).map(|(_, v)| *v)?
        };
        return Some(t * 10 + o);
    }
    map.iter().find(|(k, _)| *k == text).map(|(_, v)| *v)
}

/// Extract (hour, minute) from "9点", "9:30", "九点半", "晚上8点" style text.
fn parse_time(text: &str) -> Option<(u32, u32)> {
    let mut hour: Option<u32> = None;
    let mut minute: u32 = 0;
    // HH:MM form.
    for (i, _) in text.match_indices(':') {
        let before: String = text[..i].chars().rev().take_while(|c| c.is_ascii_digit()).collect::<String>().chars().rev().collect();
        let after: String = text[i + 1..].chars().take_while(|c| c.is_ascii_digit()).collect();
        if let (Ok(h), Ok(m)) = (before.parse::<u32>(), after.parse::<u32>()) {
            if h < 24 && m < 60 {
                hour = Some(h);
                minute = m;
            }
        }
    }
    if hour.is_none() {
        if let Some(pos) = text.find('点') {
            let before = &text[..pos];
            let digits: String = before.chars().rev().take_while(|c| c.is_ascii_digit()).collect::<String>().chars().rev().collect();
            if let Ok(h) = digits.parse::<u32>() {
                if h < 24 {
                    hour = Some(h);
                }
            } else {
                let tail: String = before.chars().rev().take(3).collect::<String>().chars().rev().collect();
                for len in (1..=tail.chars().count()).rev() {
                    let candidate: String = tail.chars().skip(tail.chars().count() - len).collect();
                    if let Some(h) = chinese_number(&candidate) {
                        if h < 24 {
                            hour = Some(h);
                            break;
                        }
                    }
                }
            }
            let after = &text[pos + '点'.len_utf8()..];
            if after.starts_with('半') {
                minute = 30;
            } else {
                let digits: String = after.chars().take_while(|c| c.is_ascii_digit()).collect();
                if let Ok(m) = digits.parse::<u32>() {
                    if m < 60 {
                        minute = m;
                    }
                }
            }
        }
    }
    let mut hour = hour?;
    if (text.contains("晚上") || text.contains("下午") || text.contains("傍晚")) && hour < 12 {
        hour += 12;
    }
    if text.contains("中午") && hour < 12 {
        hour = 12;
    }
    Some((hour % 24, minute))
}

fn next_daily_epoch(hour: u32, minute: u32, weekday: Option<u32>) -> i64 {
    use chrono::{Datelike, TimeZone};
    let tz = chrono_tz::Asia::Shanghai;
    let now = chrono::Utc::now().with_timezone(&tz);
    for add_days in 0..8 {
        let date = (now + chrono::Duration::days(add_days)).date_naive();
        if let Some(want) = weekday {
            if date.weekday().num_days_from_sunday() != want {
                continue;
            }
        }
        if let Some(candidate) = tz
            .with_ymd_and_hms(date.year(), date.month(), date.day(), hour, minute, 0)
            .single()
        {
            if candidate > now {
                return candidate.timestamp();
            }
        }
    }
    now.timestamp() + 86400
}

/// Parse a natural-language wish into a schedule. Returns Err with a Chinese hint.
pub fn parse_wish(text: &str) -> Result<Wish, String> {
    let text = text.trim().to_owned();
    if text.is_empty() || text.len() > 1024 {
        return Err("愿望内容为空或太长".into());
    }
    let now_epoch = chrono::Utc::now().timestamp();
    let id = format!("wish-{now_epoch}");
    let needs_confirmation = IRREVERSIBLE.iter().any(|k| text.contains(k));
    let mut wish = Wish {
        id,
        text: text.clone(),
        kind: "daily".into(),
        hour: 9,
        minute: 0,
        weekday: None,
        interval_minutes: None,
        next_run_epoch: None,
        enabled: true,
        needs_confirmation,
        last_status: None,
        last_summary: None,
        credits_used: 0.0,
    };
    // Interval: 每X分钟 / 每X小时
    if text.contains('每') && (text.contains("分钟") || text.contains("小时")) && !text.contains("每天") && !text.contains("每周") {
        let digits: String = text.chars().filter(|c| c.is_ascii_digit()).collect();
        let amount: u64 = digits.parse().unwrap_or(1).max(1);
        let minutes = if text.contains("小时") { amount * 60 } else { amount };
        wish.kind = "interval".into();
        wish.interval_minutes = Some(minutes.max(5));
        wish.next_run_epoch = Some(now_epoch + (minutes.max(5) as i64) * 60);
        return Ok(wish);
    }
    // Relative: X分钟后 / X小时后 (once)
    if text.contains("分钟后") || text.contains("小时后") {
        let digits: String = text.chars().filter(|c| c.is_ascii_digit()).collect();
        let amount: i64 = digits.parse().unwrap_or(30).max(1);
        let seconds = if text.contains("小时后") { amount * 3600 } else { amount * 60 };
        wish.kind = "once".into();
        wish.next_run_epoch = Some(now_epoch + seconds);
        return Ok(wish);
    }
    let (hour, minute) = parse_time(&text).unwrap_or((9, 0));
    wish.hour = hour;
    wish.minute = minute;
    if text.contains("每周") || text.contains("星期") || text.contains("周") && text.contains("每") {
        let days = [("周日", 0), ("星期天", 0), ("周一", 1), ("周二", 2), ("周三", 3), ("周四", 4), ("周五", 5), ("周六", 6),
                    ("星期一", 1), ("星期二", 2), ("星期三", 3), ("星期四", 4), ("星期五", 5), ("星期六", 6)];
        wish.weekday = days.iter().find(|(k, _)| text.contains(k)).map(|(_, v)| *v);
        wish.kind = "weekly".into();
        wish.next_run_epoch = Some(next_daily_epoch(hour, minute, wish.weekday.or(Some(1))));
        return Ok(wish);
    }
    if text.contains("明天") {
        wish.kind = "once".into();
        wish.next_run_epoch = Some(next_daily_epoch(hour, minute, None).max(now_epoch + 3600));
        return Ok(wish);
    }
    // Default: daily (每天 or bare time).
    wish.kind = "daily".into();
    wish.next_run_epoch = Some(next_daily_epoch(hour, minute, None));
    Ok(wish)
}

fn advance(wish: &mut Wish) {
    let now_epoch = chrono::Utc::now().timestamp();
    wish.next_run_epoch = match wish.kind.as_str() {
        "daily" => Some(next_daily_epoch(wish.hour, wish.minute, None)),
        "weekly" => Some(next_daily_epoch(wish.hour, wish.minute, wish.weekday.or(Some(1)))),
        "interval" => Some(now_epoch + (wish.interval_minutes.unwrap_or(60).max(5) as i64) * 60),
        _ => {
            wish.enabled = false;
            None
        }
    };
}

pub fn list_wishes() -> Vec<Wish> {
    store().lock().map(|w| w.clone()).unwrap_or_default()
}

pub fn create_wish(text: &str) -> Result<Wish, String> {
    let wish = parse_wish(text)?;
    let mut wishes = store().lock().map_err(|_| "wish store lock".to_string())?;
    if wishes.len() >= 64 {
        return Err("愿望太多了，先删几个".into());
    }
    wishes.push(wish.clone());
    persist(&wishes);
    ensure_scheduler();
    Ok(wish)
}

pub fn delete_wish(id: &str) -> bool {
    if let Ok(mut wishes) = store().lock() {
        let before = wishes.len();
        wishes.retain(|w| w.id != id);
        persist(&wishes);
        return wishes.len() != before;
    }
    false
}

pub fn confirm_wish(id: &str) -> bool {
    if let Ok(mut wishes) = store().lock() {
        if let Some(wish) = wishes.iter_mut().find(|w| w.id == id) {
            wish.needs_confirmation = false;
            persist(&wishes);
            ensure_scheduler();
            return true;
        }
    }
    false
}

pub fn get_wish(id: &str) -> Option<Wish> {
    store().lock().ok()?.iter().find(|w| w.id == id).cloned()
}

fn update_wish(id: &str, status: &str, summary: &str, credits: f64, advance_schedule: bool) {
    if let Ok(mut wishes) = store().lock() {
        if let Some(wish) = wishes.iter_mut().find(|w| w.id == id) {
            wish.last_status = Some(status.to_owned());
            wish.last_summary = Some(summary.chars().take(500).collect());
            wish.credits_used += credits;
            if advance_schedule {
                advance(wish);
            }
        }
        persist(&wishes);
    }
}

fn append_report(wish: &Wish, status: &str, summary: &str, screenshot: Option<&str>) {
    let _ = std::fs::create_dir_all(state_dir());
    let line = json!({
        "wish_id": wish.id, "text": wish.text, "status": status,
        "summary": summary, "screenshot": screenshot,
        "epoch": chrono::Utc::now().timestamp(),
    });
    if let Ok(mut file) = std::fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(state_dir().join("wish-reports.jsonl"))
    {
        use std::io::Write;
        let _ = writeln!(file, "{line}");
    }
    crate::agent::log_line_pub(format!("wish {} {status}: {summary}", wish.id));
}

/// Fire one wish now: delegate to the local agent, retry once on failure,
/// record credits + result screenshot, report. Runs on a scheduler thread.
pub fn run_wish_now(id: &str) -> Result<(), String> {
    let wish = get_wish(id).ok_or("愿望不存在")?;
    if wish.needs_confirmation {
        return Err("该愿望涉及不可逆动作，需先确认（confirm）".into());
    }
    ensure_scheduler();
    let wish_id = id.to_owned();
    std::thread::spawn(move || execute_wish(&wish_id));
    Ok(())
}

fn execute_wish(id: &str) {
    let Some(wish) = get_wish(id) else { return };
    let mut last_error = String::new();
    for attempt in 1..=2 {
        let tokens_before = crate::agent::tokens_used_total();
        match crate::agent::delegate_and_wait(&wish.text, 30, 600_000) {
            Ok(summary) => {
                let credits = crate::agent::credits_for_tokens(
                    crate::agent::tokens_used_total().saturating_sub(tokens_before),
                );
                let screenshot = crate::agent::save_result_screenshot(id);
                update_wish(id, "done", &summary, credits, true);
                append_report(&wish, "done", &summary, screenshot.as_deref());
                return;
            }
            Err(error) => {
                last_error = error;
                if attempt == 1 {
                    std::thread::sleep(std::time::Duration::from_secs(20));
                }
            }
        }
    }
    update_wish(id, "failed", &last_error, 0.0, true);
    append_report(&wish, "failed", &last_error, None);
}

fn ensure_scheduler() {
    static STARTED: OnceLock<()> = OnceLock::new();
    STARTED.get_or_init(|| {
        std::thread::spawn(|| loop {
            drain_wish_requests();
            std::thread::sleep(std::time::Duration::from_secs(30));
            let now = chrono::Utc::now().timestamp();
            let due: Vec<String> = list_wishes()
                .into_iter()
                .filter(|w| {
                    w.enabled
                        && !w.needs_confirmation
                        && w.next_run_epoch.map(|t| t <= now).unwrap_or(false)
                })
                .map(|w| w.id)
                .collect();
            for id in due {
                // Mark as running first so a long run cannot double-fire.
                update_wish(&id, "running", "执行中", 0.0, false);
                if let Ok(mut wishes) = store().lock() {
                    if let Some(wish) = wishes.iter_mut().find(|w| w.id == id) {
                        wish.next_run_epoch = Some(now + 3600);
                    }
                    persist(&wishes);
                }
                execute_wish(&id);
            }
        });
    });
}

/// Start the scheduler (daemon boot / first wish call).
pub fn init() {
    ensure_scheduler();
}

/// Consume wish creation requests written by the app UI (wish-requests.jsonl).
fn drain_wish_requests() {
    let path = state_dir().join("wish-requests.jsonl");
    let Ok(text) = std::fs::read_to_string(&path) else {
        return;
    };
    if text.trim().is_empty() {
        return;
    }
    let _ = std::fs::write(&path, "");
    for line in text.lines() {
        if let Ok(value) = serde_json::from_str::<Value>(line) {
            if let Some(wish_text) = value.get("text").and_then(Value::as_str) {
                let _ = create_wish(wish_text);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_schedules() {
        let w = parse_wish("每天早上9点游戏签到").unwrap();
        assert_eq!(w.kind, "daily");
        assert_eq!((w.hour, w.minute), (9, 0));
        assert!(!w.needs_confirmation);
        let w = parse_wish("每天晚上8点半发送日报").unwrap();
        assert_eq!((w.hour, w.minute), (20, 30));
        assert!(w.needs_confirmation);
        let w = parse_wish("每周一10:30整理文件").unwrap();
        assert_eq!(w.kind, "weekly");
        assert_eq!(w.weekday, Some(1));
        let w = parse_wish("每30分钟检查一次消息").unwrap();
        assert_eq!(w.kind, "interval");
        assert_eq!(w.interval_minutes, Some(30));
        let w = parse_wish("30分钟后提醒我喝水").unwrap();
        assert_eq!(w.kind, "once");
    }
}
