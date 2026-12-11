//! Damped spring used for every motion in the island.
//! Slightly under-damped so shapes overshoot a little and settle,
//! like `cubic-bezier(.34,1.35,.64,1)` in the design.

#[derive(Clone, Copy, Debug)]
pub struct Spring {
    pub x: f32,
    pub v: f32,
    pub target: f32,
    stiffness: f32,
    damping: f32,
    /// When true the value never goes below 0 on its way to 0 (no negative overshoot),
    /// so an absorbed drop does not flip inside out.
    floor_at_zero: bool,
}

impl Spring {
    pub const fn new(stiffness: f32, damping: f32) -> Self {
        Self { x: 0.0, v: 0.0, target: 0.0, stiffness, damping, floor_at_zero: true }
    }

    pub const fn free(stiffness: f32, damping: f32) -> Self {
        Self { x: 0.0, v: 0.0, target: 0.0, stiffness, damping, floor_at_zero: false }
    }

    pub fn snap(&mut self, value: f32) {
        self.x = value;
        self.v = 0.0;
        self.target = value;
    }

    pub fn settled(&self) -> bool {
        (self.x - self.target).abs() < 0.0015 && self.v.abs() < 0.0015
    }

    /// Advance by `dt` seconds. Returns true while still moving.
    pub fn step(&mut self, dt: f32) -> bool {
        if self.settled() {
            self.x = self.target;
            self.v = 0.0;
            return false;
        }
        // fixed 4 ms sub-steps keep it stable on slow frames
        let mut left = dt.min(0.1);
        while left > 0.0 {
            let h = left.min(0.004);
            let a = -self.stiffness * (self.x - self.target) - self.damping * self.v;
            self.v += a * h;
            self.x += self.v * h;
            if self.floor_at_zero && self.target <= 0.0 && self.x < 0.0 {
                self.x = 0.0;
                self.v = 0.0;
            }
            left -= h;
        }
        if self.settled() {
            self.x = self.target;
            self.v = 0.0;
            return false;
        }
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reaches_target_and_overshoots() {
        let mut s = Spring::new(220.0, 19.0);
        s.target = 1.0;
        let mut max = 0.0f32;
        let mut t = 0.0;
        while s.step(1.0 / 60.0) {
            max = max.max(s.x);
            t += 1.0 / 60.0;
            assert!(t < 3.0, "spring never settled");
        }
        assert!((s.x - 1.0).abs() < 1e-6);
        assert!(max > 1.0, "expected a little overshoot, got {max}");
    }

    #[test]
    fn floor_at_zero_when_closing() {
        let mut s = Spring::new(220.0, 19.0);
        s.snap(1.0);
        s.target = 0.0;
        for _ in 0..200 {
            s.step(1.0 / 60.0);
            assert!(s.x >= 0.0);
        }
    }
}
