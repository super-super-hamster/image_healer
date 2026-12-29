// 标记段类型枚举
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MarkerKind {
    Soi,
    Eoi,
    Restart(u8),
    Sof(u8),
    Dqt,
    Dht,
    Dac,
    Sos,
    Dri,
    Dnl,
    Dhp,
    Exp,
    App(u8),
    Com,
    Tem,
    Unknown(u8),
}

impl MarkerKind {
    pub fn from_code(code: u8) -> Self {
        use MarkerKind::*;
        match code {
            0x01 => Tem,
            0xD8 => Soi,
            0xD9 => Eoi,
            0xD0..=0xD7 => Restart(code - 0xD0),
            0xC0..=0xC3 | 0xC5..=0xC7 | 0xC9..=0xCB | 0xCD..=0xCF => Sof(code),
            0xC4 => Dht,
            0xCC => Dac,
            0xDA => Sos,
            0xDB => Dqt,
            0xDC => Dnl,
            0xDD => Dri,
            0xDE => Dhp,
            0xDF => Exp,
            0xE0..=0xEF => App(code - 0xE0),
            0xFE => Com,
            other => Unknown(other),
        }
    }

    pub fn has_length(self) -> bool {
        !matches!(self, Self::Soi | Self::Eoi | Self::Restart(_) | Self::Tem)
    }
}

struct Cursor<'a> {
    data: &'a [u8],
    pos: usize,
}

impl<'a> Cursor<'a> {
    fn read_u8(&mut self) -> Result<u8, String> {
        let b = *self.data.get(self.pos).ok_or("文件提前结束")?;
        self.pos += 1;
        Ok(b)
    }
}