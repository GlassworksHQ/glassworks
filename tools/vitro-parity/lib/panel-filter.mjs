// Open the recorder filter for a panel capture.
export async function expandFilter(filter) {
  await filter.locator('ha-expansion-panel #summary').evaluate((el) => el.click());
}
