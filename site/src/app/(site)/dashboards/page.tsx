import { GalleryPage, galleryMetadata } from "./GalleryPage";

export const metadata = galleryMetadata("en");

export default function Gallery() {
  return <GalleryPage lang="en" />;
}
