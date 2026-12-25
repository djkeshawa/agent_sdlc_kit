/** 185 -> "3:05", 3729 -> "1:02:09" */
export function formatLength(seconds) {
  const two = (n) => String(n).padStart(2, '0');
  const hours = Math.floor(seconds / 3600);
  const minutes = Math.floor((seconds % 3600) / 60);
  return hours > 0 ? `${hours}:${two(minutes)}:${two(seconds % 60)}` : `${minutes}:${two(seconds % 60)}`;
}

export function describe(playlist) {
  const total = playlist.songs.reduce((sum, song) => sum + song.seconds, 0);
  return `${playlist.name} (${playlist.songs.length} songs, ${formatLength(total)})`;
}
