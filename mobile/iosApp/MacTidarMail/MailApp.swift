import MailUI
import UIKit

@main
final class AppDelegate: UIResponder, UIApplicationDelegate {
    func application(_ application: UIApplication, configurationForConnecting session: UISceneSession, options: UIScene.ConnectionOptions) -> UISceneConfiguration {
        let configuration = UISceneConfiguration(name: nil, sessionRole: session.role)
        configuration.delegateClass = SceneDelegate.self
        return configuration
    }
}

final class SceneDelegate: UIResponder, UIWindowSceneDelegate {
    var window: UIWindow?

    func scene(_ scene: UIScene, willConnectTo session: UISceneSession, options: UIScene.ConnectionOptions) {
        guard let scene = scene as? UIWindowScene else { return }
        let window = UIWindow(windowScene: scene)
        window.rootViewController = RootController()
        window.makeKeyAndVisible()
        self.window = window
    }
}

/// Holds the shared screens and gives the status bar the right colour for each one.
final class RootController: UIViewController {
    private var darkIcons = false
    override var preferredStatusBarStyle: UIStatusBarStyle { darkIcons ? .darkContent : .lightContent }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = UIColor(named: "LaunchBackground")
        #if DEBUG
        // Test builds can also open a made-up mailbox that never touches the internet.
        let sample = true
        #else
        let sample = false
        #endif
        let screens = Platform_iosKt.MainViewController(auth: CognitoAuth(), offerSample: sample) { [weak self] dark in
            guard let self, self.darkIcons != dark.boolValue else { return }
            self.darkIcons = dark.boolValue
            self.setNeedsStatusBarAppearanceUpdate()
        }
        addChild(screens)
        screens.view.frame = view.bounds
        screens.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(screens.view)
        screens.didMove(toParent: self)
    }
}
