//! [`BlockRevision`]: a chunk's blocks' version, for readers that keep what they read (the
//! Java mods' block reads).

/// A number for a chunk's blocks as they are, so a reader can keep what it read: new for
/// each chunk made, each copy of one (a clone may then be changed in any way) and each block
/// set on it ([`super::Chunk::set`]). Java mods' block reads keep whole sections while it stays.
pub struct BlockRevision(u64);
static NEXT: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(1);
impl BlockRevision {
    pub(super) fn next() -> Self {
        Self(NEXT.fetch_add(1, std::sync::atomic::Ordering::Relaxed))
    }
    /// Above every number given so far, and below every later one: a chunk whose own is higher changed since.
    pub fn mark() -> u64 {
        Self::next().0
    }
    pub fn get(&self) -> u64 {
        self.0
    }
}
impl Clone for BlockRevision {
    fn clone(&self) -> Self {
        Self::next()
    }
}
