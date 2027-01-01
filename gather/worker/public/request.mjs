// Where a page of ours sends a request that needs a maintainer's sign-in: these routes of this origin, nowhere else.
const routes = [
  '/checks/index.json',
  '/github',
  '/integrations',
  '/kiln-beta',
  '/kiln-reports',
  '/kiln-stats',
  '/maintainer-access',
  '/revisions',
  '/rooms',
  '/rooms/frame',
  '/seat',
  '/workspace',
  '/workspace/frame',
];
/** `item` is what follows the route, such as `/<id>`, and `query` is an object. The rest goes to fetch() as it is. */
export async function request(route, { item = '', query = {}, ...init } = {}) {
  if (routes.includes(route)) {
    const url = new URL(route + item, location.origin);
    url.search = new URLSearchParams(query);
    // An item can't lead anywhere else either, for example with "..".
    if (url.origin === location.origin && url.pathname === route + item) return fetch(url, init);
  }
  throw Error('Not a route of Gather');
}
