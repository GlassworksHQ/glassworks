/** A number already written in English ("41.9 s", "3.6 fps") with [lang]'s decimal mark: a comma in all but English. */
export const decimal = (lang: string, text: string) => (lang === "en" ? text : text.replace(/(\d)\.(\d)/g, "$1,$2"));
