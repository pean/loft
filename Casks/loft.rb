# The cask for loft's stable channel. The macos-release workflow rewrites
# `version` and `sha256` for every stable release.
#
#   brew tap pean/loft https://github.com/pean/loft
#   brew install --cask pean/loft/loft
cask "loft" do
  version "0.1.20"
  sha256 "5d9cb608656c6a46fe58cd5e1ba57925d0ebff9b52b0c3cebd2f48a3b31bb4b6"

  url "https://github.com/pean/loft/releases/download/macos-v#{version}/loft_#{version}_universal.dmg"
  name "loft"
  desc "Feature-poor Gmail client for reaching and keeping inbox zero"
  homepage "https://github.com/pean/loft"

  # loft updates itself, so `brew upgrade` leaves it alone
  auto_updates true
  depends_on macos: ">= :big_sur"

  app "loft.app"

  # The app isn't signed with an Apple Developer ID, so macOS would block it.
  postflight do
    system_command "/usr/bin/xattr",
                   args: ["-dr", "com.apple.quarantine", "#{appdir}/loft.app"]
  end

  zap trash: [
    "~/.config/loft",
    "~/.local/state/loft",
  ]
end
