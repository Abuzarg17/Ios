#!/bin/bash
# Makes PrintJet.xcodeproj from xcodegen.yml, for the iPhone build and the simulator
# screenshots on the GitHub macOS runners. Needs XcodeGen (brew install xcodegen).
set -euo pipefail
cd "$(dirname "$0")"

# The app icon: an asset catalog made from the same 1024-px picture xtool uses.
icons=XcodeAssets/Assets.xcassets/AppIcon.appiconset
mkdir -p "$icons"
cp Resources/AppIcon.png "$icons/AppIcon.png"
echo '{ "info": { "author": "xcode", "version": 1 } }' > XcodeAssets/Assets.xcassets/Contents.json
cat > "$icons/Contents.json" <<'JSON'
{
  "images": [ { "filename": "AppIcon.png", "idiom": "universal", "platform": "ios", "size": "1024x1024" } ],
  "info": { "author": "xcode", "version": 1 }
}
JSON

# The version comes from Info.plist, so Settings shows the same version xtool builds do.
version=$(plutil -extract CFBundleShortVersionString raw Info.plist)
build=$(plutil -extract CFBundleVersion raw Info.plist)
sed -e "s/@VERSION@/$version/" -e "s/@BUILD@/$build/" xcodegen.yml > project.yml
xcodegen generate --spec project.yml
echo "PrintJet.xcodeproj: version $version ($build)"
