// A panel owner has no account, so this browser remembers their seat until the
// session ends. Closing a tab must never lock somebody out of their own session.
const name = 'gather.seats';
const read = () => {
  try {
    const seats = JSON.parse(localStorage.getItem(name));
    return seats && typeof seats === 'object' ? seats : {};
  } catch {
    return {};
  }
};
const write = (seats) => {
  try {
    localStorage.setItem(name, JSON.stringify(seats));
  } catch {
    /* Private windows keep the seat for this tab only. */
  }
};
export function keep(key, details) {
  const seats = read();
  seats[key.slice(0, 24)] = { ...details, key, at: Date.now() };
  write(seats);
}
export function drop(key) {
  const seats = read();
  // A late answer about an old key must not take a newer seat in the same room with it.
  if (seats[key.slice(0, 24)]?.key !== key) return;
  Reflect.deleteProperty(seats, key.slice(0, 24));
  write(seats);
}
export function list() {
  // The server is the authority. A room lasts a month after anyone's last activity, so it can outlast
  // the owner's last visit by more than that.
  const oldest = Date.now() - 180 * 86400000;
  return Object.values(read())
    .filter((s) => /^[a-f0-9]{64}$/.test(s?.key) && s.at > oldest)
    .sort((a, b) => b.at - a.at);
}
