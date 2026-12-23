// Apart from ThemeToggle, a client module: there the server only gets a reference to this string, not the string.

/** Where a picked theme is remembered on this browser. */
export const THEME_KEY = "theme";

/** Runs in <head> and sets the picked theme before the first paint. */
export const THEME_SCRIPT = `try{var t=localStorage.getItem("${THEME_KEY}");if(t==="light"||t==="dark")document.documentElement.dataset.theme=t}catch(e){}`;
