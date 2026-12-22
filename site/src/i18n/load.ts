import type { Catalog } from "@glassworks/i18n";
import de from "./catalogs/site/de.json";
import en from "./catalogs/site/en.json";
import es from "./catalogs/site/es.json";
import fr from "./catalogs/site/fr.json";
import it from "./catalogs/site/it.json";
import nl from "./catalogs/site/nl.json";
import pl from "./catalogs/site/pl.json";
import ptBR from "./catalogs/site/pt-BR.json";
import sv from "./catalogs/site/sv.json";
import deData from "./data/de.json";
import esData from "./data/es.json";
import frData from "./data/fr.json";
import itData from "./data/it.json";
import nlData from "./data/nl.json";
import plData from "./data/pl.json";
import ptBRData from "./data/pt-BR.json";
import svData from "./data/sv.json";
import deShards from "../../../core/src/main/resources/dev/glassworks/i18n/shards/de.json";
import enShards from "../../../core/src/main/resources/dev/glassworks/i18n/shards/en.json";
import esShards from "../../../core/src/main/resources/dev/glassworks/i18n/shards/es.json";
import frShards from "../../../core/src/main/resources/dev/glassworks/i18n/shards/fr.json";
import itShards from "../../../core/src/main/resources/dev/glassworks/i18n/shards/it.json";
import nlShards from "../../../core/src/main/resources/dev/glassworks/i18n/shards/nl.json";
import plShards from "../../../core/src/main/resources/dev/glassworks/i18n/shards/pl.json";
import ptBRShards from "../../../core/src/main/resources/dev/glassworks/i18n/shards/pt-BR.json";
import svShards from "../../../core/src/main/resources/dev/glassworks/i18n/shards/sv.json";

/** The site's catalogs by language. */
export const catalogs: Readonly<Record<string, Catalog>> = { en, de, fr, es, nl, it, "pt-BR": ptBR, pl, sv };

/** The repo's own data in each language: the English text, and what it says there. */
export const data: Readonly<Record<string, Readonly<Record<string, string>>>> = {
  de: deData, fr: frData, es: esData, nl: nlData, it: itData, "pt-BR": ptBRData, pl: plData, sv: svData,
};

/** The app's own texts for its Shards page (core), by language: /shards shows each shard's line from there. */
export const shardWords: Readonly<Record<string, Catalog>> = {
  en: enShards, de: deShards, fr: frShards, es: esShards, nl: nlShards, it: itShards, "pt-BR": ptBRShards, pl: plShards, sv: svShards,
};
