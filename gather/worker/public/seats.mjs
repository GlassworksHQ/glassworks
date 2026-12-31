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
  Reflect.deleteProperty(seats, key.slice(0, 24));
  write(seats);
}
export function list() {
  // The server is the authority. A room lasts a week after anyone's last activity, so it can outlast
  // the owner's last visit by more than that.
  const oldest = Date.now() - 60 * 86400000;
  return Object.values(read())
    .filter((s) => /^[a-f0-9]{64}$/.test(s?.key) && s.at > oldest)
    .sort((a, b) => b.at - a.at);
}
