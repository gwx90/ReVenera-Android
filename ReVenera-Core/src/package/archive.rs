//! RVP v1 only permits three STORED entries in this exact order, followed by
//! one matching central directory. No ZIP extraction or attacker-selected paths.
use super::{
    Checked,
    RvpError::{self, Format},
};
use ring::signature::{RsaPublicKeyComponents, RSA_PKCS1_2048_8192_SHA256};

struct Zip<'a> {
    bytes: &'a [u8],
    pos: usize,
}
impl<'a> Zip<'a> {
    fn take(&mut self, n: usize) -> Checked<&'a [u8]> {
        let end = self.pos.checked_add(n).ok_or(Format)?;
        let slice = self.bytes.get(self.pos..end).ok_or(Format)?;
        self.pos = end;
        Ok(slice)
    }
    fn word(&mut self) -> Checked<usize> {
        Ok(u16::from_le_bytes(self.take(2)?.try_into().unwrap()) as usize)
    }
    fn long(&mut self) -> Checked<usize> {
        Ok(u32::from_le_bytes(self.take(4)?.try_into().unwrap()) as usize)
    }
    fn name(&mut self, name: &[u8], central: bool, offset: usize) -> Checked<()> {
        if self.word()? != name.len() || self.word()? != 0 {
            return Err(Format);
        }
        if central {
            if self.long()? != 0 {
                return Err(Format);
            } // comment length and disk number
            self.take(2)?;
            let attr = self.long()?;
            if attr & 0x10 != 0 || !matches!(attr >> 28, 0 | 8) || self.long()? != offset {
                return Err(Format);
            }
        }
        if self.take(name.len())? != name {
            return Err(Format);
        }
        Ok(())
    }
}

pub(super) fn contents(bytes: &[u8]) -> Checked<[&[u8]; 3]> {
    if bytes.len() > 32768 {
        return Err(RvpError::Size);
    }
    let mut zip = Zip { bytes, pos: 0 };
    let mut entries = Vec::with_capacity(3);
    for (name, limit) in [
        ("manifest.json", 16384),
        ("publisher.der", 512),
        ("signature.bin", 384),
    ] {
        let offset = zip.pos;
        if zip.long()? != 0x04034b50 {
            return Err(Format);
        }
        let start = zip.pos;
        zip.take(2)?;
        if !matches!(zip.word()?, 0 | 0x800) || zip.word()? != 0 {
            return Err(Format);
        }
        zip.take(4)?;
        let crc = zip.long()?;
        let length = zip.long()?;
        if !(1..=limit).contains(&length) || zip.long()? != length {
            return Err(Format);
        }
        let fields = &bytes[start..zip.pos];
        zip.name(name.as_bytes(), false, offset)?;
        let body = zip.take(length)?;
        if crc32fast::hash(body) as usize != crc {
            return Err(Format);
        }
        entries.push((offset, name, fields, body));
    }
    let directory = zip.pos;
    for &(offset, name, fields, _) in &entries {
        if zip.long()? != 0x02014b50 {
            return Err(Format);
        }
        zip.take(2)?;
        if zip.take(fields.len())? != fields {
            return Err(Format);
        }
        zip.name(name.as_bytes(), true, offset)?;
    }
    let size = zip.pos - directory;
    if zip.long()? != 0x06054b50
        || zip.long()? != 0
        || zip.word()? != 3
        || zip.word()? != 3
        || zip.long()? != size
        || zip.long()? != directory
        || zip.word()? != 0
        || zip.pos != bytes.len()
    {
        return Err(Format);
    }
    Ok([entries[0].3, entries[1].3, entries[2].3])
}

pub(super) fn verify(manifest: &[u8], key: &[u8], signature: &[u8]) -> Checked<()> {
    // The signed profile admits exactly one canonical X.509 SubjectPublicKeyInfo
    // encoding for a 3072-bit RSA public modulus and the fixed exponent 65537.
    const PREFIX: &[u8] = &[
        0x30, 0x82, 0x01, 0xa2, 0x30, 0x0d, 0x06, 0x09, 0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01,
        0x01, 0x01, 0x05, 0x00, 0x03, 0x82, 0x01, 0x8f, 0x00, 0x30, 0x82, 0x01, 0x8a, 0x02, 0x82,
        0x01, 0x81, 0x00,
    ];
    let modulus = key
        .strip_prefix(PREFIX)
        .and_then(|data| data.strip_suffix(&[2, 3, 1, 0, 1]))
        .filter(|n| n.len() == 384 && n[0] & 0x80 != 0)
        .ok_or(RvpError::Key)?;
    let message = [b"ReVenera RVP v1\x00".as_slice(), manifest].concat();
    RsaPublicKeyComponents {
        n: modulus,
        e: &[1, 0, 1],
    }
    .verify(&RSA_PKCS1_2048_8192_SHA256, &message, signature)
    .map_err(|_| RvpError::Signature)
}
