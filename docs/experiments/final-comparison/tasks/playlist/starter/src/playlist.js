/** 185 -> "3:05" */
export function formatLength(seconds) {
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`;
}

export function describe(playlist) {
  return `${playlist.name} (${playlist.songs.length} songs)`;
}
