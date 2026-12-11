//! The island's brain.
//!
//! Rule of the design ("Karma"):
//! * Rings are for things that last: media, timer, charging. They wrap the lens and nest.
//! * Drops are for things that arrive: a notification, a call, and the dial that opens
//!   from the lens. They fall out of the lens as liquid and are sucked back when done.
//!
//! The engine never runs on its own. The Android side calls `frame()` only while
//! something moves, and otherwise sleeps until `next_wake()` milliseconds have passed.
//! When nothing is going on, `next_wake()` is -1 and no code runs at all.

use crate::spring::Spring;

/// Indices into the snapshot the Android side draws from. Keep in sync with `Snap.kt`.
pub mod snap {
    pub const MEDIA_VIS: usize = 0;
    pub const MEDIA_R: usize = 1;
    pub const MEDIA_PROG: usize = 2;
    pub const TIMER_VIS: usize = 3;
    pub const TIMER_R: usize = 4;
    pub const TIMER_FRAC: usize = 5;
    pub const TIMER_SECS: usize = 6;
    pub const CHARGE_VIS: usize = 7;
    pub const CHARGE_R: usize = 8;
    pub const CHARGE_FILL: usize = 9;
    pub const CHARGE_DOT: usize = 10;
    pub const CHARGE_LEVEL: usize = 11;
    pub const DROP_P: usize = 12;
    pub const DROP_KIND: usize = 13;
    pub const DROP_ID: usize = 14;
    pub const DIAL_P: usize = 15;
    pub const PLAYING: usize = 16;
    pub const PULSE: usize = 17;
    pub const WINDOW: usize = 18;
    pub const MEDIA_POS_S: usize = 19;
    pub const MEDIA_DUR_S: usize = 20;
    pub const LEN: usize = 24;
}

pub const DROP_NONE: u8 = 0;
pub const DROP_NOTIF: u8 = 1;
pub const DROP_CALL: u8 = 2;

pub const WINDOW_HIDDEN: f32 = -1.0;
pub const WINDOW_SMALL: f32 = 0.0;
pub const WINDOW_DROP: f32 = 1.0;
pub const WINDOW_DIAL: f32 = 2.0;

const NOTIF_SHOW_MS: i64 = 4_000;
const CHARGE_SHOW_MS: i64 = 3_500;
const RING_SINGLE: f32 = 15.0;
const RING_INNER: f32 = 14.0;
const RING_OUTER: f32 = 22.0;

#[derive(Clone, Copy, Debug)]
struct Media {
    pos_ms: i64,
    dur_ms: i64,
    playing: bool,
    at_ms: i64,
    speed: f32,
}

impl Media {
    fn pos_at(&self, now: i64) -> i64 {
        let p = if self.playing {
            self.pos_ms + ((now - self.at_ms) as f32 * self.speed) as i64
        } else {
            self.pos_ms
        };
        if self.dur_ms > 0 { p.clamp(0, self.dur_ms) } else { p.max(0) }
    }
    fn progress(&self, now: i64) -> f32 {
        if self.dur_ms <= 0 { 0.0 } else { self.pos_at(now) as f32 / self.dur_ms as f32 }
    }
}

#[derive(Clone, Copy, Debug)]
struct Timer {
    end_ms: i64,
    total_ms: i64,
}

#[derive(Clone, Copy, Debug)]
struct Charge {
    level: f32,
    until_ms: i64,
}

#[derive(Clone, Copy, Debug)]
struct Drop {
    kind: u8,
    id: i32,
    until_ms: Option<i64>,
}

pub struct Engine {
    media: Option<Media>,
    timer: Option<Timer>,
    charge: Option<Charge>,
    drop: Option<Drop>,
    /// What the falling/absorbing drop looks like; outlives `drop` while it is sucked back.
    shown_kind: u8,
    shown_id: i32,
    dial_open: bool,
    screen_on: bool,
    /// While the finger turns the dial, the ring follows the finger, not the player.
    scrub: Option<f32>,
    last_frame: Option<i64>,

    s_media: Spring,
    s_timer: Spring,
    s_charge: Spring,
    s_media_r: Spring,
    s_timer_r: Spring,
    s_charge_r: Spring,
    s_charge_fill: Spring,
    s_charge_dot: Spring,
    s_drop: Spring,
    s_dial: Spring,

    pub out: [f32; snap::LEN],
}

impl Default for Engine {
    fn default() -> Self { Self::new() }
}

impl Engine {
    pub fn new() -> Self {
        let mut e = Self {
            media: None,
            timer: None,
            charge: None,
            drop: None,
            shown_kind: DROP_NONE,
            shown_id: 0,
            dial_open: false,
            screen_on: true,
            scrub: None,
            last_frame: None,
            s_media: Spring::new(260.0, 26.0),
            s_timer: Spring::new(260.0, 26.0),
            s_charge: Spring::new(260.0, 26.0),
            s_media_r: Spring::free(300.0, 20.0),
            s_timer_r: Spring::free(300.0, 20.0),
            s_charge_r: Spring::free(300.0, 20.0),
            s_charge_fill: Spring::new(60.0, 15.0),
            s_charge_dot: Spring::new(300.0, 30.0),
            s_drop: Spring::new(190.0, 17.0),
            s_dial: Spring::new(170.0, 17.0),
            out: [0.0; snap::LEN],
        };
        e.s_media_r.snap(RING_SINGLE);
        e.s_timer_r.snap(RING_SINGLE);
        e.s_charge_r.snap(RING_SINGLE);
        e
    }

    // ---------------------------------------------------------------- events

    pub fn set_media(&mut self, present: bool, pos_ms: i64, dur_ms: i64, playing: bool, at_ms: i64, speed: f32) {
        if !present {
            self.media = None;
            self.dial_open = false;
            self.scrub = None;
            return;
        }
        self.media = Some(Media {
            pos_ms,
            dur_ms,
            playing,
            at_ms,
            speed: if speed > 0.0 { speed } else { 1.0 },
        });
    }

    /// Play/pause tapped: show it at once instead of waiting for the player's callback.
    pub fn set_playing(&mut self, playing: bool, now: i64) {
        if let Some(m) = self.media.as_mut() {
            m.pos_ms = m.pos_at(now);
            m.at_ms = now;
            m.playing = playing;
        }
    }

    /// `end_ms` <= 0 clears the timer.
    pub fn set_timer(&mut self, end_ms: i64, now: i64) {
        if end_ms <= now {
            self.timer = None;
            return;
        }
        let left = end_ms - now;
        self.timer = Some(match self.timer {
            // keep the first seen total so the arc keeps melting the same way
            Some(t) if t.total_ms >= left => Timer { end_ms, total_ms: t.total_ms },
            _ => Timer { end_ms, total_ms: left },
        });
    }

    pub fn charge_plugged(&mut self, level: f32, now: i64) {
        self.charge = Some(Charge { level: level.clamp(0.0, 1.0), until_ms: now + CHARGE_SHOW_MS });
        self.s_charge_fill.snap(0.0);
    }

    pub fn charge_unplugged(&mut self) {
        self.charge = None;
    }

    pub fn show_notif(&mut self, id: i32, now: i64) {
        if matches!(self.drop, Some(d) if d.kind == DROP_CALL) {
            return; // a ringing call is more important than a message
        }
        self.dial_open = false;
        self.drop = Some(Drop { kind: DROP_NOTIF, id, until_ms: Some(now + NOTIF_SHOW_MS) });
        self.shown_kind = DROP_NOTIF;
        self.shown_id = id;
    }

    pub fn show_call(&mut self, id: i32) {
        self.dial_open = false;
        self.drop = Some(Drop { kind: DROP_CALL, id, until_ms: None });
        self.shown_kind = DROP_CALL;
        self.shown_id = id;
    }

    pub fn end_call(&mut self, id: i32) {
        if matches!(self.drop, Some(d) if d.kind == DROP_CALL && d.id == id) {
            self.drop = None;
        }
    }

    /// Absorb whatever drop is out (tap, swipe up, call answered).
    pub fn dismiss_drop(&mut self) {
        self.drop = None;
    }

    /// Lens tapped. Returns what happened: 0 nothing, 1 dial opened, 2 dial closed, 3 drop absorbed.
    pub fn tap_lens(&mut self) -> i32 {
        if self.drop.is_some() {
            self.drop = None;
            3
        } else if self.dial_open {
            self.dial_open = false;
            2
        } else if self.media.is_some() {
            self.dial_open = true;
            1
        } else {
            0
        }
    }

    pub fn close_dial(&mut self) {
        self.dial_open = false;
        self.scrub = None;
    }

    pub fn dial_is_open(&self) -> bool {
        self.dial_open
    }

    /// Finger on the dial ring. `frac` 0..1 clockwise from the top. Returns the position in ms.
    pub fn scrub(&mut self, frac: f32) -> i64 {
        let f = frac.clamp(0.0, 0.999);
        self.scrub = Some(f);
        match self.media {
            Some(m) if m.dur_ms > 0 => (m.dur_ms as f32 * f) as i64,
            _ => 0,
        }
    }

    /// Finger lifted. Returns the position to seek to (or -1).
    pub fn scrub_end(&mut self, now: i64) -> i64 {
        let Some(f) = self.scrub.take() else { return -1 };
        match self.media.as_mut() {
            Some(m) if m.dur_ms > 0 => {
                let pos = (m.dur_ms as f32 * f) as i64;
                // assume the seek lands; the player's next state update corrects us
                m.pos_ms = pos;
                m.at_ms = now;
                pos
            }
            _ => -1,
        }
    }

    pub fn set_screen(&mut self, on: bool) {
        self.screen_on = on;
        self.last_frame = None;
        if !on {
            // waking up should not replay a half-finished animation
            self.settle_all();
        }
    }

    // ---------------------------------------------------------------- frames

    fn expire(&mut self, now: i64) {
        if matches!(self.charge, Some(c) if now >= c.until_ms) {
            self.charge = None;
        }
        if matches!(self.timer, Some(t) if now >= t.end_ms) {
            self.timer = None;
        }
        if matches!(self.drop, Some(Drop { until_ms: Some(u), .. }) if now >= u) {
            self.drop = None;
        }
    }

    fn set_targets(&mut self) {
        let media = self.media.is_some();
        let timer = self.timer.is_some();
        let charge = self.charge.is_some();

        self.s_media.target = media as u8 as f32;
        self.s_timer.target = timer as u8 as f32;
        self.s_charge.target = charge as u8 as f32;

        // nest: media inside, timer outside, charge shrinks to a dot under the lens
        let both = media && timer;
        self.s_media_r.target = if both { RING_INNER } else { RING_SINGLE };
        self.s_timer_r.target = if both { RING_OUTER } else { RING_SINGLE };
        let charge_dot = charge && (media || timer);
        self.s_charge_dot.target = charge_dot as u8 as f32;
        self.s_charge_r.target = RING_SINGLE;
        if let Some(c) = self.charge {
            self.s_charge_fill.target = c.level;
        }

        self.s_drop.target = self.drop.is_some() as u8 as f32;
        self.s_dial.target = (self.dial_open && media) as u8 as f32;
    }

    fn springs(&mut self) -> [&mut Spring; 10] {
        [
            &mut self.s_media,
            &mut self.s_timer,
            &mut self.s_charge,
            &mut self.s_media_r,
            &mut self.s_timer_r,
            &mut self.s_charge_r,
            &mut self.s_charge_fill,
            &mut self.s_charge_dot,
            &mut self.s_drop,
            &mut self.s_dial,
        ]
    }

    fn settle_all(&mut self) {
        self.set_targets();
        for s in self.springs() {
            let t = s.target;
            s.snap(t);
        }
        if self.drop.is_none() {
            self.shown_kind = DROP_NONE;
        }
    }

    /// Advance to `now` (ms, elapsedRealtime) and fill `out`.
    /// Returns true if another frame is needed right away.
    pub fn frame(&mut self, now: i64) -> bool {
        self.expire(now);
        self.set_targets();

        let dt = match self.last_frame {
            Some(t) => ((now - t) as f32 / 1000.0).clamp(0.0, 0.05),
            None => 1.0 / 60.0,
        };
        let mut moving = false;
        for s in self.springs() {
            moving |= s.step(dt);
        }

        if self.drop.is_none() && self.s_drop.x <= 0.0005 {
            self.shown_kind = DROP_NONE;
        }

        let ringing = self.shown_kind == DROP_CALL && self.drop.is_some();
        let animating = moving || ringing;
        self.last_frame = if animating { Some(now) } else { None };
        self.write(now);
        animating
    }

    fn write(&mut self, now: i64) {
        use snap::*;
        let o = &mut self.out;
        *o = [0.0; LEN];

        o[MEDIA_VIS] = self.s_media.x;
        o[MEDIA_R] = self.s_media_r.x;
        if let Some(m) = self.media {
            o[MEDIA_PROG] = self.scrub.unwrap_or_else(|| m.progress(now));
            o[PLAYING] = m.playing as u8 as f32;
            let pos = match self.scrub {
                Some(f) => (m.dur_ms as f32 * f) as i64,
                None => m.pos_at(now),
            };
            o[MEDIA_POS_S] = (pos / 1000) as f32;
            o[MEDIA_DUR_S] = (m.dur_ms / 1000) as f32;
        }

        o[TIMER_VIS] = self.s_timer.x;
        o[TIMER_R] = self.s_timer_r.x;
        if let Some(t) = self.timer {
            let left = (t.end_ms - now).max(0);
            o[TIMER_FRAC] = left as f32 / t.total_ms.max(1) as f32;
            // round up so the label shows 4:32 for the whole second
            o[TIMER_SECS] = ((left + 999) / 1000) as f32;
        }

        o[CHARGE_VIS] = self.s_charge.x;
        o[CHARGE_R] = self.s_charge_r.x;
        o[CHARGE_FILL] = self.s_charge_fill.x;
        o[CHARGE_DOT] = self.s_charge_dot.x;
        o[CHARGE_LEVEL] = self.charge.map(|c| c.level).unwrap_or(0.0);

        o[DROP_P] = self.s_drop.x;
        o[DROP_KIND] = self.shown_kind as f32;
        o[DROP_ID] = self.shown_id as f32;
        o[DIAL_P] = self.s_dial.x;
        o[PULSE] = if self.shown_kind == DROP_CALL {
            let ph = (now.rem_euclid(1600)) as f32 / 1600.0;
            0.5 - 0.5 * (ph * std::f32::consts::TAU).cos()
        } else {
            0.0
        };

        let dial_out = self.dial_open || self.s_dial.x > 0.001;
        let drop_out = self.drop.is_some() || self.s_drop.x > 0.001;
        let anything = o[MEDIA_VIS] > 0.001 || o[TIMER_VIS] > 0.001 || o[CHARGE_VIS] > 0.001;
        o[WINDOW] = if dial_out {
            WINDOW_DIAL
        } else if drop_out {
            WINDOW_DROP
        } else if anything {
            WINDOW_SMALL
        } else {
            WINDOW_HIDDEN
        };
    }

    /// Milliseconds until the island needs to be redrawn without any new event,
    /// or -1 if it can sleep until the next event.
    pub fn next_wake(&self, now: i64) -> i64 {
        if !self.screen_on {
            return -1;
        }
        let mut wake = i64::MAX;
        let mut at = |ms: i64| wake = wake.min(ms.max(0));

        if let Some(c) = self.charge {
            at(c.until_ms - now);
        }
        if let Some(Drop { until_ms: Some(u), .. }) = self.drop {
            at(u - now);
        }
        if let Some(t) = self.timer {
            let left = t.end_ms - now;
            // tick on the second boundary so the label changes exactly
            let r = left.rem_euclid(1000);
            at(if r == 0 { 1000 } else { r });
        }
        if let Some(m) = self.media {
            if m.playing && m.dur_ms > 0 {
                if self.dial_open {
                    // the dial shows seconds
                    at(1000 - m.pos_at(now).rem_euclid(1000));
                } else {
                    // the small ring is ~94 px around; it moves under 1 px per second
                    at(2_000);
                }
            }
        }
        if wake == i64::MAX { -1 } else { wake }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use snap::*;

    fn run(e: &mut Engine, from: i64, ms: i64) -> i64 {
        let mut t = from;
        while t < from + ms {
            t += 16;
            e.frame(t);
        }
        t
    }

    #[test]
    fn idle_sleeps_forever_and_hides() {
        let mut e = Engine::new();
        assert!(!e.frame(0));
        assert_eq!(e.next_wake(0), -1);
        assert_eq!(e.out[WINDOW], WINDOW_HIDDEN);
    }

    #[test]
    fn media_ring_and_progress() {
        let mut e = Engine::new();
        e.set_media(true, 47_000, 201_000, true, 0, 1.0);
        let t = run(&mut e, 0, 1500);
        assert!((e.out[MEDIA_VIS] - 1.0).abs() < 0.01);
        let expected = (47_000 + t) as f32 / 201_000.0;
        assert!((e.out[MEDIA_PROG] - expected).abs() < 0.001);
        assert_eq!(e.out[WINDOW], WINDOW_SMALL);
        assert_eq!(e.next_wake(t), 2_000);
        assert!(!e.frame(t + 16));
    }

    #[test]
    fn paused_media_does_not_wake() {
        let mut e = Engine::new();
        e.set_media(true, 0, 1000, false, 0, 1.0);
        run(&mut e, 0, 1500);
        assert_eq!(e.next_wake(1500), -1);
    }

    #[test]
    fn media_and_timer_nest() {
        let mut e = Engine::new();
        e.set_media(true, 0, 100_000, true, 0, 1.0);
        e.set_timer(272_000, 0);
        let t = run(&mut e, 0, 1500);
        assert!((e.out[MEDIA_R] - RING_INNER).abs() < 0.05);
        assert!((e.out[TIMER_R] - RING_OUTER).abs() < 0.05);
        assert!(e.next_wake(t) <= 1000);
    }

    #[test]
    fn timer_label_rounds_up_and_expires() {
        let mut e = Engine::new();
        e.set_timer(272_000, 0);
        e.frame(500);
        assert_eq!(e.out[TIMER_SECS], 272.0);
        assert_eq!(e.next_wake(500), 500);
        run(&mut e, 271_900, 600);
        assert!(e.timer.is_none());
    }

    #[test]
    fn charge_fills_then_leaves() {
        let mut e = Engine::new();
        e.charge_plugged(0.72, 0);
        let t = run(&mut e, 0, 2500);
        assert!((e.out[CHARGE_FILL] - 0.72).abs() < 0.01);
        let t = run(&mut e, t, 2000);
        assert!(e.charge.is_none());
        let t = run(&mut e, t, 1000);
        assert_eq!(e.out[WINDOW], WINDOW_HIDDEN);
        assert_eq!(e.next_wake(t), -1);
    }

    #[test]
    fn charge_becomes_dot_next_to_media() {
        let mut e = Engine::new();
        e.set_media(true, 0, 100_000, false, 0, 1.0);
        e.charge_plugged(0.5, 0);
        run(&mut e, 0, 1000);
        assert!(e.out[CHARGE_DOT] > 0.99);
    }

    #[test]
    fn notif_drops_then_is_absorbed() {
        let mut e = Engine::new();
        e.set_media(true, 0, 100_000, true, 0, 1.0);
        e.show_notif(7, 0);
        let t = run(&mut e, 0, 1500);
        assert!(e.out[DROP_P] > 0.98);
        assert_eq!(e.out[DROP_KIND], DROP_NOTIF as f32);
        assert_eq!(e.out[DROP_ID], 7.0);
        assert_eq!(e.out[WINDOW], WINDOW_DROP);
        assert!(e.next_wake(t) <= NOTIF_SHOW_MS - 1500);
        // media ring stays while the drop is out
        assert!(e.out[MEDIA_VIS] > 0.99);
        let t = run(&mut e, t, 3000);
        assert!(e.drop.is_none());
        // the kind stays visible while it is being sucked back, then clears
        let _ = run(&mut e, t, 1500);
        assert_eq!(e.out[DROP_P], 0.0);
        assert_eq!(e.out[DROP_KIND], 0.0);
        assert_eq!(e.out[WINDOW], WINDOW_SMALL);
    }

    #[test]
    fn notif_does_not_replace_call() {
        let mut e = Engine::new();
        e.show_call(1);
        e.show_notif(2, 0);
        e.frame(16);
        assert_eq!(e.out[DROP_KIND], DROP_CALL as f32);
        assert_eq!(e.out[DROP_ID], 1.0);
    }

    #[test]
    fn call_keeps_animating_until_ended() {
        let mut e = Engine::new();
        e.show_call(3);
        let t = run(&mut e, 0, 3000);
        assert!(e.frame(t + 16), "ringing call pulses");
        e.end_call(3);
        let t = run(&mut e, t + 16, 2000);
        assert!(!e.frame(t + 16));
    }

    #[test]
    fn lens_tap_opens_and_closes_dial() {
        let mut e = Engine::new();
        assert_eq!(e.tap_lens(), 0);
        e.set_media(true, 0, 100_000, false, 0, 1.0);
        assert_eq!(e.tap_lens(), 1);
        run(&mut e, 0, 1500);
        assert_eq!(e.out[WINDOW], WINDOW_DIAL);
        assert!(e.out[DIAL_P] > 0.98);
        assert_eq!(e.tap_lens(), 2);
        run(&mut e, 1500, 1500);
        assert_eq!(e.out[WINDOW], WINDOW_SMALL);
    }

    #[test]
    fn scrubbing_moves_ring_and_seeks() {
        let mut e = Engine::new();
        e.set_media(true, 0, 200_000, true, 0, 1.0);
        e.tap_lens();
        assert_eq!(e.scrub(0.5), 100_000);
        e.frame(100);
        assert_eq!(e.out[MEDIA_PROG], 0.5);
        assert_eq!(e.scrub_end(100), 100_000);
        e.frame(1100);
        assert!((e.out[MEDIA_POS_S] - 101.0).abs() < 0.01);
    }

    #[test]
    fn pause_freezes_position_at_once() {
        let mut e = Engine::new();
        e.set_media(true, 10_000, 100_000, true, 0, 1.0);
        e.set_playing(false, 5_000);
        e.frame(9_000);
        assert_eq!(e.out[PLAYING], 0.0);
        assert_eq!(e.out[MEDIA_POS_S], 15.0);
        assert_eq!(e.next_wake(9_000), -1);
    }

    #[test]
    fn screen_off_sleeps() {
        let mut e = Engine::new();
        e.set_media(true, 0, 100_000, true, 0, 1.0);
        e.set_timer(60_000, 0);
        e.set_screen(false);
        assert_eq!(e.next_wake(0), -1);
    }
}
