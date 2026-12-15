// A capture retry reuses the page. Clicking an already expanded summary would close it.
export async function expandFilter(filter) {
  if (await filter.evaluate((el) => el.expanded)) return;
  await filter.locator('ha-expansion-panel #summary').evaluate((el) => el.click());
}
