//! A QR code encoder for the one case PhoneSync needs: version 4 (33 x 33 modules),
//! error correction level L, byte mode, up to 78 bytes of text.
//!
//! Follows ISO/IEC 18004. Reading order: `encode` builds the data bits, adds the
//! error correction, draws the fixed patterns, places the bits, then picks the mask
//! with the lowest penalty.

pub const SIZE: usize = 33;
pub const MAX_BYTES: usize = 78;
const DATA_CODEWORDS: usize = 80;
const EC_CODEWORDS: usize = 20;
/// Error correction level L, as written in the format bits.
const EC_LEVEL_L: u32 = 0b01;

pub struct Qr {
    /// Row by row, `true` is a dark module.
    modules: [[bool; SIZE]; SIZE],
}

impl Qr {
    pub fn dark(&self, x: usize, y: usize) -> bool {
        self.modules[y][x]
    }
}

/// Returns `None` when the text is longer than `MAX_BYTES`.
pub fn encode(text: &str) -> Option<Qr> {
    let data = text.as_bytes();
    if data.len() > MAX_BYTES {
        return None;
    }
    let codewords = with_error_correction(&data_codewords(data));

    let mut base = Grid::new();
    base.draw_fixed_patterns();
    base.place(&codewords);

    let mut best: Option<(u32, [[bool; SIZE]; SIZE])> = None;
    for mask in 0..8 {
        let mut grid = Grid { modules: base.modules, fixed: base.fixed };
        grid.apply_mask(mask);
        grid.draw_format_bits(mask);
        let score = penalty(&grid.modules);
        if best.as_ref().is_none_or(|(s, _)| score < *s) {
            best = Some((score, grid.modules));
        }
    }
    best.map(|(_, modules)| Qr { modules })
}

// ---- Data bits -----------------------------------------------------------

/// Mode (byte), length, the text, a terminator and padding, as 80 bytes.
fn data_codewords(data: &[u8]) -> Vec<u8> {
    let mut bits: Vec<bool> = Vec::new();
    push_bits(&mut bits, 0b0100, 4);
    push_bits(&mut bits, data.len() as u32, 8);
    for &b in data {
        push_bits(&mut bits, b as u32, 8);
    }
    let capacity = DATA_CODEWORDS * 8;
    let terminator = (capacity - bits.len()).min(4);
    push_bits(&mut bits, 0, terminator);
    while !bits.len().is_multiple_of(8) {
        bits.push(false);
    }
    let mut bytes: Vec<u8> = bits.chunks(8).map(|c| c.iter().fold(0u8, |acc, &b| (acc << 1) | b as u8)).collect();
    let mut pad = 0xEC;
    while bytes.len() < DATA_CODEWORDS {
        bytes.push(pad);
        pad = if pad == 0xEC { 0x11 } else { 0xEC };
    }
    bytes
}

fn push_bits(bits: &mut Vec<bool>, value: u32, count: usize) {
    for i in (0..count).rev() {
        bits.push((value >> i) & 1 == 1);
    }
}

// ---- Error correction (Reed-Solomon over GF(256)) -------------------------

fn with_error_correction(data: &[u8]) -> Vec<u8> {
    let divisor = reed_solomon_divisor(EC_CODEWORDS);
    let mut remainder = vec![0u8; EC_CODEWORDS];
    for &b in data {
        let factor = b ^ remainder.remove(0);
        remainder.push(0);
        for (r, &d) in remainder.iter_mut().zip(&divisor) {
            *r ^= gf_multiply(d, factor);
        }
    }
    let mut all = data.to_vec();
    all.extend(remainder);
    all
}

/// The coefficients of (x - 2^0)(x - 2^1)...(x - 2^(degree-1)), without the leading 1.
fn reed_solomon_divisor(degree: usize) -> Vec<u8> {
    let mut result = vec![0u8; degree];
    result[degree - 1] = 1;
    let mut root = 1u8;
    for _ in 0..degree {
        for j in 0..degree {
            result[j] = gf_multiply(result[j], root);
            if j + 1 < degree {
                result[j] ^= result[j + 1];
            }
        }
        root = gf_multiply(root, 2);
    }
    result
}

/// Multiplication in GF(256) with the QR polynomial x^8 + x^4 + x^3 + x^2 + 1.
fn gf_multiply(x: u8, y: u8) -> u8 {
    let mut z: u32 = 0;
    for i in (0..8).rev() {
        z = (z << 1) ^ ((z >> 7) * 0x11D);
        z ^= ((y as u32 >> i) & 1) * x as u32;
    }
    z as u8
}

// ---- The module grid -------------------------------------------------------

struct Grid {
    modules: [[bool; SIZE]; SIZE],
    /// Modules that belong to a fixed pattern: the mask must not touch them.
    fixed: [[bool; SIZE]; SIZE],
}

impl Grid {
    fn new() -> Grid {
        Grid { modules: [[false; SIZE]; SIZE], fixed: [[false; SIZE]; SIZE] }
    }

    fn set_fixed(&mut self, x: usize, y: usize, dark: bool) {
        self.modules[y][x] = dark;
        self.fixed[y][x] = true;
    }

    fn draw_fixed_patterns(&mut self) {
        for i in 0..SIZE {
            self.set_fixed(6, i, i % 2 == 0); // timing, vertical
            self.set_fixed(i, 6, i % 2 == 0); // timing, horizontal
        }
        for (cx, cy) in [(3, 3), (SIZE - 4, 3), (3, SIZE - 4)] {
            self.draw_finder(cx, cy);
        }
        // Version 4 has a single alignment pattern, centred on (26, 26).
        for dy in -2i32..=2 {
            for dx in -2i32..=2 {
                self.set_fixed((26 + dx) as usize, (26 + dy) as usize, dx.abs().max(dy.abs()) != 1);
            }
        }
        self.draw_format_bits(0); // reserves the format areas; the real bits come later
    }

    /// A finder pattern with its white separator, centred on (cx, cy).
    fn draw_finder(&mut self, cx: usize, cy: usize) {
        for dy in -4i32..=4 {
            for dx in -4i32..=4 {
                let (x, y) = (cx as i32 + dx, cy as i32 + dy);
                if (0..SIZE as i32).contains(&x) && (0..SIZE as i32).contains(&y) {
                    let distance = dx.abs().max(dy.abs());
                    self.set_fixed(x as usize, y as usize, distance != 2 && distance != 4);
                }
            }
        }
    }

    /// The 15 format bits (level and mask), written twice, plus the always-dark module.
    fn draw_format_bits(&mut self, mask: u32) {
        let data = (EC_LEVEL_L << 3) | mask;
        let mut remainder = data;
        for _ in 0..10 {
            remainder = (remainder << 1) ^ ((remainder >> 9) * 0x537);
        }
        let bits = ((data << 10) | remainder) ^ 0x5412;
        let bit = |i: usize| (bits >> i) & 1 == 1;

        for i in 0..6 {
            self.set_fixed(8, i, bit(i));
        }
        self.set_fixed(8, 7, bit(6));
        self.set_fixed(8, 8, bit(7));
        self.set_fixed(7, 8, bit(8));
        for i in 9..15 {
            self.set_fixed(14 - i, 8, bit(i));
        }
        for i in 0..8 {
            self.set_fixed(SIZE - 1 - i, 8, bit(i));
        }
        for i in 8..15 {
            self.set_fixed(8, SIZE - 15 + i, bit(i));
        }
        self.set_fixed(8, SIZE - 8, true);
    }

    /// Writes the codeword bits into the free modules: two columns at a time,
    /// right to left, alternately upward and downward, skipping the timing column.
    fn place(&mut self, codewords: &[u8]) {
        let mut i = 0;
        let mut right = SIZE as i32 - 1;
        while right >= 1 {
            if right == 6 {
                right = 5;
            }
            for vertical in 0..SIZE {
                for j in 0..2 {
                    let x = (right - j) as usize;
                    let upward = ((right + 1) & 2) == 0;
                    let y = if upward { SIZE - 1 - vertical } else { vertical };
                    if !self.fixed[y][x] && i < codewords.len() * 8 {
                        self.modules[y][x] = (codewords[i >> 3] >> (7 - (i & 7))) & 1 == 1;
                        i += 1;
                    }
                }
            }
            right -= 2;
        }
    }

    fn apply_mask(&mut self, mask: u32) {
        for y in 0..SIZE {
            for x in 0..SIZE {
                let (r, c) = (y, x);
                let invert = match mask {
                    0 => (r + c) % 2 == 0,
                    1 => r % 2 == 0,
                    2 => c % 3 == 0,
                    3 => (r + c) % 3 == 0,
                    4 => (r / 2 + c / 3) % 2 == 0,
                    5 => (r * c) % 2 + (r * c) % 3 == 0,
                    6 => ((r * c) % 2 + (r * c) % 3) % 2 == 0,
                    _ => ((r + c) % 2 + (r * c) % 3) % 2 == 0,
                };
                if invert && !self.fixed[y][x] {
                    self.modules[y][x] ^= true;
                }
            }
        }
    }
}

// ---- Choosing the mask -------------------------------------------------------

/// The standard penalty score: lower means easier for a camera to read.
fn penalty(m: &[[bool; SIZE]; SIZE]) -> u32 {
    let mut score = 0;

    // Runs of five or more same-coloured modules in a row or column.
    for transpose in [false, true] {
        for a in 0..SIZE {
            let at = |b: usize| if transpose { m[b][a] } else { m[a][b] };
            let mut run = 1;
            for b in 1..SIZE {
                if at(b) == at(b - 1) {
                    run += 1;
                    if run == 5 {
                        score += 3;
                    } else if run > 5 {
                        score += 1;
                    }
                } else {
                    run = 1;
                }
            }
        }
    }

    // 2 x 2 blocks of one colour.
    for y in 0..SIZE - 1 {
        for x in 0..SIZE - 1 {
            let c = m[y][x];
            if c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1] {
                score += 3;
            }
        }
    }

    // Patterns that look like a finder pattern (dark-light-dark-dark-dark-light-dark) with light around it.
    const FINDER_A: [bool; 11] = [true, false, true, true, true, false, true, false, false, false, false];
    const FINDER_B: [bool; 11] = [false, false, false, false, true, false, true, true, true, false, true];
    for transpose in [false, true] {
        for a in 0..SIZE {
            for start in 0..=SIZE - 11 {
                let window: Vec<bool> = (0..11).map(|k| if transpose { m[start + k][a] } else { m[a][start + k] }).collect();
                if window == FINDER_A || window == FINDER_B {
                    score += 40;
                }
            }
        }
    }

    // Balance of dark and light modules.
    let dark = m.iter().flatten().filter(|&&d| d).count() as u32;
    let total = (SIZE * SIZE) as u32;
    let off_balance = (dark * 20).abs_diff(total * 10);
    score += 10 * (off_balance.div_ceil(total).saturating_sub(1));

    score
}

#[cfg(test)]
mod tests {
    use super::*;

    fn render(qr: &Qr) -> String {
        (0..SIZE)
            .map(|y| (0..SIZE).map(|x| if qr.dark(x, y) { '#' } else { '.' }).collect::<String>())
            .collect::<Vec<_>>()
            .join("\n")
    }

    #[test]
    fn accepts_78_bytes_and_refuses_79() {
        assert!(encode(&"a".repeat(78)).is_some());
        assert!(encode(&"a".repeat(79)).is_none());
    }

    #[test]
    fn finder_patterns_are_in_three_corners() {
        let qr = encode("hello").unwrap();
        for (ox, oy) in [(0, 0), (SIZE - 7, 0), (0, SIZE - 7)] {
            // Dark ring, light ring, dark 3 x 3 centre.
            assert!(qr.dark(ox, oy) && qr.dark(ox + 6, oy + 6));
            assert!(!qr.dark(ox + 1, oy + 1) && qr.dark(ox + 3, oy + 3));
        }
    }

    #[test]
    fn reed_solomon_divisor_matches_the_published_one() {
        // The degree-7 generator from ISO 18004 is x^7 + 127x^6 + 122x^5 + 154x^4 + 164x^3 + 11x^2 + 68x + 117.
        assert_eq!(reed_solomon_divisor(7), vec![127, 122, 154, 164, 11, 68, 117]);
    }

    #[test]
    fn pairing_link_fits() {
        let longest = "phonesync://pair?h=255.255.255.255:65535&k=0123456789abcdef0123456789abcdef";
        assert!(longest.len() <= MAX_BYTES, "{} bytes", longest.len());
        assert!(encode(longest).is_some());
    }

    /// Checked once with an independent decoder (OpenCV) to read back exactly this text.
    #[test]
    fn golden_code() {
        let qr = encode("phonesync://pair?h=192.168.1.20:47821&k=0123456789abcdef0123456789abcdef").unwrap();
        assert_eq!(render(&qr), GOLDEN);
    }

    const GOLDEN: &str = "\
#######..#....#....#.####.#######\n\
#.....#.##.###.#.##..#..#.#.....#\n\
#.###.#..###..#....#.###..#.###.#\n\
#.###.#.##.#.#.####.#..##.#.###.#\n\
#.###.#...#.#.#....#...##.#.###.#\n\
#.....#.#.#...###...#.#.#.#.....#\n\
#######.#.#.#.#.#.#.#.#.#.#######\n\
............#..#..#..#..#........\n\
#####.#####.##.####.#..#.#.#.#.#.\n\
#.#....###....#....#.######..##.#\n\
....#.#.##.##.##........#....###.\n\
.#####.#.###..##.....#.#..#####.#\n\
..##..####.###.####.#......###.##\n\
..#..#.##.#.#.#....#.######...#.#\n\
.#..#.##....####.#..##...##..#.#.\n\
#..#.#..####....#.#.##..####.####\n\
#..##.#.##..##.#.####....#.###.##\n\
##..#..#...#..#.#..#..###.#.....#\n\
####..#.#....#####..#...#.##.###.\n\
#...##..#.#...###..#.#.#...#.##..\n\
.####.###...##.#.###...##...#...#\n\
##......##.#.##.##.########..#..#\n\
#..#.#####..#..#..#..##.###.#..#.\n\
#..##..#.......##.####.###..###..\n\
#.##..#.#.#.##.#.##.....#####....\n\
........####.##.##.#.####...#.###\n\
#######.#......##.#.#.###.#.##.#.\n\
#.....#..#.##.#......##.#...#.#..\n\
#.###.#.#.#.####.#..#...######..#\n\
#.###.#.####....#.##..###..##....\n\
#.###.#.##..#..#..#..#...###...#.\n\
#.....#.#####.#....#.#.#....#.#..\n\
#######.###.####.#..#...##..#..#.";
}
