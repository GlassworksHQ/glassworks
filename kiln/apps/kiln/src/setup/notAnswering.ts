/** The app on the device isn't answering yet, and nothing says the device is gone: it may only be starting. */
export class NotAnswering extends Error {
  override name = 'NotAnswering';
  constructor(readonly app: string, message: string) { super(message); }
}
