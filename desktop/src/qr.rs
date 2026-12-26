const FIRST_VERSION: usize = 4;

struct Version {
    data: usize,
    blocks: usize,
    ec: usize,
    align: &'static [usize],
}

const VERSIONS: [Version; 12] = [
    Version { data: 80, blocks: 1, ec: 20, align: &[6, 26] },
    Version { data: 108, blocks: 1, ec: 26, align: &[6, 30] },
    Version { data: 136, blocks: 2, ec: 18, align: &[6, 34] },
    Version { data: 156, blocks: 2, ec: 20, align: &[6, 22, 38] },
    Version { data: 194, blocks: 2, ec: 24, align: &[6, 24, 42] },
    Version { data: 232, blocks: 2, ec: 30, align: &[6, 26, 46] },
    Version { data: 274, blocks: 4, ec: 18, align: &[6, 28, 50] },
    Version { data: 324, blocks: 4, ec: 20, align: &[6, 30, 54] },
    Version { data: 370, blocks: 4, ec: 24, align: &[6, 32, 58] },
    Version { data: 428, blocks: 4, ec: 26, align: &[6, 34, 62] },
    Version { data: 461, blocks: 4, ec: 30, align: &[6, 26, 46, 66] },
    Version { data: 523, blocks: 6, ec: 22, align: &[6, 26, 48, 70] },
];

fn size_of(version: usize) -> usize {
    17 + 4 * version
}

fn count_bits(version: usize) -> usize {
    if version < 10 { 8 } else { 16 }
}

fn capacity(version: usize) -> usize {
    (VERSIONS[version - FIRST_VERSION].data * 8 - 4 - count_bits(version)) / 8
}
const EC_LEVEL_L: u32 = 0b01;

pub struct Qr {
    modules: Vec<Vec<bool>>,
}

impl Qr {
    pub fn size(&self) -> usize {
        self.modules.len()
    }

    pub fn dark(&self, x: usize, y: usize) -> bool {
        self.modules[y][x]
    }
}

pub fn encode(text: &str) -> Option<Qr> {
    let data = text.as_bytes();
    let number = (FIRST_VERSION..FIRST_VERSION + VERSIONS.len()).find(|&v| data.len() <= capacity(v))?;
    let codewords = with_error_correction(&data_codewords(data, number), number);

    let mut base = Grid::new(number);
    base.draw_fixed_patterns();
    base.place(&codewords);

    let mut best: Option<(u32, Vec<Vec<bool>>)> = None;
    for mask in 0..8 {
        let mut grid = base.clone();
        grid.apply_mask(mask);
        grid.draw_format_bits(mask);
        let score = penalty(&grid.modules);
        if best.as_ref().is_none_or(|(s, _)| score < *s) {
            best = Some((score, grid.modules));
        }
    }
    best.map(|(_, modules)| Qr { modules })
}

fn data_codewords(data: &[u8], version: usize) -> Vec<u8> {
    let size = VERSIONS[version - FIRST_VERSION].data;
    let mut bits: Vec<bool> = Vec::new();
    push_bits(&mut bits, 0b0100, 4);
    push_bits(&mut bits, data.len() as u32, count_bits(version));
    for &b in data {
        push_bits(&mut bits, b as u32, 8);
    }
    let terminator = (size * 8 - bits.len()).min(4);
    push_bits(&mut bits, 0, terminator);
    while !bits.len().is_multiple_of(8) {
        bits.push(false);
    }
    let mut bytes: Vec<u8> = bits.chunks(8).map(|c| c.iter().fold(0u8, |acc, &b| (acc << 1) | b as u8)).collect();
    let mut pad = 0xEC;
    while bytes.len() < size {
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

fn with_error_correction(data: &[u8], version: usize) -> Vec<u8> {
    let spec = &VERSIONS[version - FIRST_VERSION];
    let short = data.len() / spec.blocks;
    let long_from = spec.blocks - data.len() % spec.blocks;
    let divisor = reed_solomon_divisor(spec.ec);
    let mut rest = data;
    let blocks: Vec<(&[u8], Vec<u8>)> = (0..spec.blocks)
        .map(|i| {
            let (block, after) = rest.split_at(short + usize::from(i >= long_from));
            rest = after;
            (block, remainder(block, &divisor))
        })
        .collect();
    let mut all: Vec<u8> = (0..=short).flat_map(|i| blocks.iter().filter_map(move |(d, _)| d.get(i).copied())).collect();
    all.extend((0..spec.ec).flat_map(|i| blocks.iter().map(move |(_, e)| e[i])));
    all
}

fn remainder(data: &[u8], divisor: &[u8]) -> Vec<u8> {
    let mut remainder = vec![0u8; divisor.len()];
    for &b in data {
        let factor = b ^ remainder.remove(0);
        remainder.push(0);
        for (r, &d) in remainder.iter_mut().zip(divisor) {
            *r ^= gf_multiply(d, factor);
        }
    }
    remainder
}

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

fn gf_multiply(x: u8, y: u8) -> u8 {
    let mut z: u32 = 0;
    for i in (0..8).rev() {
        z = (z << 1) ^ ((z >> 7) * 0x11D);
        z ^= ((y as u32 >> i) & 1) * x as u32;
    }
    z as u8
}

#[derive(Clone)]
struct Grid {
    version: usize,
    size: usize,
    modules: Vec<Vec<bool>>,
    fixed: Vec<Vec<bool>>,
}

impl Grid {
    fn new(version: usize) -> Grid {
        let size = size_of(version);
        Grid { version, size, modules: vec![vec![false; size]; size], fixed: vec![vec![false; size]; size] }
    }

    fn set_fixed(&mut self, x: usize, y: usize, dark: bool) {
        self.modules[y][x] = dark;
        self.fixed[y][x] = true;
    }

    fn draw_fixed_patterns(&mut self) {
        let size = self.size;
        for i in 0..size {
            self.set_fixed(6, i, i % 2 == 0);
            self.set_fixed(i, 6, i % 2 == 0);
        }
        for (cx, cy) in [(3, 3), (size - 4, 3), (3, size - 4)] {
            self.draw_finder(cx, cy);
        }
        let align = VERSIONS[self.version - FIRST_VERSION].align;
        let last = align[align.len() - 1];
        for &cx in align {
            for &cy in align {
                if (cx, cy) != (6, 6) && (cx, cy) != (6, last) && (cx, cy) != (last, 6) {
                    self.draw_alignment(cx, cy);
                }
            }
        }
        self.draw_format_bits(0);
        self.draw_version_bits();
    }

    fn draw_alignment(&mut self, cx: usize, cy: usize) {
        for dy in -2i32..=2 {
            for dx in -2i32..=2 {
                self.set_fixed((cx as i32 + dx) as usize, (cy as i32 + dy) as usize, dx.abs().max(dy.abs()) != 1);
            }
        }
    }

    fn draw_version_bits(&mut self) {
        if self.version < 7 {
            return;
        }
        let version = self.version as u32;
        let mut remainder = version;
        for _ in 0..12 {
            remainder = (remainder << 1) ^ ((remainder >> 11) * 0x1F25);
        }
        let bits = (version << 12) | remainder;
        for i in 0..18 {
            let dark = (bits >> i) & 1 == 1;
            let (a, b) = (self.size - 11 + i % 3, i / 3);
            self.set_fixed(a, b, dark);
            self.set_fixed(b, a, dark);
        }
    }

    fn draw_finder(&mut self, cx: usize, cy: usize) {
        for dy in -4i32..=4 {
            for dx in -4i32..=4 {
                let (x, y) = (cx as i32 + dx, cy as i32 + dy);
                if (0..self.size as i32).contains(&x) && (0..self.size as i32).contains(&y) {
                    let distance = dx.abs().max(dy.abs());
                    self.set_fixed(x as usize, y as usize, distance != 2 && distance != 4);
                }
            }
        }
    }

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
            self.set_fixed(self.size - 1 - i, 8, bit(i));
        }
        for i in 8..15 {
            self.set_fixed(8, self.size - 15 + i, bit(i));
        }
        self.set_fixed(8, self.size - 8, true);
    }

    fn place(&mut self, codewords: &[u8]) {
        let mut i = 0;
        let mut right = self.size as i32 - 1;
        while right >= 1 {
            if right == 6 {
                right = 5;
            }
            for vertical in 0..self.size {
                for j in 0..2 {
                    let x = (right - j) as usize;
                    let upward = ((right + 1) & 2) == 0;
                    let y = if upward { self.size - 1 - vertical } else { vertical };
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
        for y in 0..self.size {
            for x in 0..self.size {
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

fn penalty(m: &[Vec<bool>]) -> u32 {
    let size = m.len();
    let mut score = 0;

    for transpose in [false, true] {
        for a in 0..size {
            let at = |b: usize| if transpose { m[b][a] } else { m[a][b] };
            let mut run = 1;
            for b in 1..size {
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

    for y in 0..size - 1 {
        for x in 0..size - 1 {
            let c = m[y][x];
            if c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1] {
                score += 3;
            }
        }
    }

    const FINDER_A: [bool; 11] = [true, false, true, true, true, false, true, false, false, false, false];
    const FINDER_B: [bool; 11] = [false, false, false, false, true, false, true, true, true, false, true];
    for transpose in [false, true] {
        for a in 0..size {
            for start in 0..=size - 11 {
                let window: Vec<bool> = (0..11).map(|k| if transpose { m[start + k][a] } else { m[a][start + k] }).collect();
                if window == FINDER_A || window == FINDER_B {
                    score += 40;
                }
            }
        }
    }

    let dark = m.iter().flatten().filter(|&&d| d).count() as u32;
    let total = (size * size) as u32;
    let off_balance = (dark * 20).abs_diff(total * 10);
    score += 10 * (off_balance.div_ceil(total).saturating_sub(1));

    score
}

#[cfg(test)]
mod tests {
    use super::*;

    fn render(qr: &Qr) -> String {
        (0..qr.size())
            .map(|y| (0..qr.size()).map(|x| if qr.dark(x, y) { '#' } else { '.' }).collect::<String>())
            .collect::<Vec<_>>()
            .join("\n")
    }

    #[test]
    fn grows_with_the_text_and_refuses_what_cannot_fit() {
        for (length, version) in [(1, 4), (78, 4), (79, 5), (106, 5), (107, 6), (230, 9), (231, 10), (271, 10), (520, 15)] {
            assert_eq!(encode(&"a".repeat(length)).unwrap().size(), size_of(version), "{length} bytes");
        }
        assert!(encode(&"a".repeat(521)).is_none());
    }

    #[test]
    fn finder_patterns_are_in_three_corners() {
        let qr = encode("hello").unwrap();
        for (ox, oy) in [(0, 0), (qr.size() - 7, 0), (0, qr.size() - 7)] {
            assert!(qr.dark(ox, oy) && qr.dark(ox + 6, oy + 6));
            assert!(!qr.dark(ox + 1, oy + 1) && qr.dark(ox + 3, oy + 3));
        }
    }

    #[test]
    fn reed_solomon_divisor_matches_the_published_one() {
        assert_eq!(reed_solomon_divisor(7), vec![127, 122, 154, 164, 11, 68, 117]);
    }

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
