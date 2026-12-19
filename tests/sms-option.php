<?php

declare(strict_types=1);

// App Review rejects apps that ship messaging code they do not offer (guideline
// 2.5.19, "hidden features"): the plugin compiled the MessageUI composer and
// linked MessageUI into every app that only read contacts, and merged the
// SENDTO smsto: query on Android. The composer is now the "sms" option
// (push-in/pam-team#737). This checks, on Linux, what an app gets with the
// option off and on.

use Pam\Native\Cli\Project\PluginPlans;
use Pam\Native\Cli\Project\Project;

$root = dirname(__DIR__);
$descriptor = json_decode((string) file_get_contents($root.'/pam-native.plugin.json'), true, flags: JSON_THROW_ON_ERROR);
$option = $descriptor['options']['flags']['sms'] ?? null;
$assert(($descriptor['options']['configKey'] ?? null) === 'contacts' && is_array($option), 'the plugin declares plugins.contacts.sms');
$assert(version_compare($descriptor['pamNative']['minimum'], '1.58.0', '>='), 'PAM_OPTION_<FLAG> needs PAM Native 1.58.0: an older core would compile the composer out for every app');

/** Swift sources as compiled with or without PAM_OPTION_SMS (other #if blocks are kept). */
$swiftFor = static function (bool $on) use ($root): string {
    $compiled = '';
    foreach (glob($root.'/ios/Sources/*.swift') ?: [] as $file) {
        $stack = [];
        foreach (file($file) ?: [] as $line) {
            $directive = trim($line);
            if (preg_match('/^#if\s+(!?)PAM_OPTION_SMS$/D', $directive, $match) === 1) {
                $stack[] = [true, $on !== ($match[1] === '!')];
                continue;
            }
            if (str_starts_with($directive, '#if')) {
                $stack[] = [false, true];
            } elseif ($directive === '#else' && $stack !== [] && $stack[count($stack) - 1][0]) {
                $stack[count($stack) - 1][1] = !$stack[count($stack) - 1][1];
                continue;
            } elseif (str_starts_with($directive, '#elseif') && $stack !== [] && $stack[count($stack) - 1][0]) {
                throw new RuntimeException(basename($file).': #elseif after #if PAM_OPTION_SMS is not evaluated by this test');
            } elseif ($directive === '#endif') {
                if (array_pop($stack)[0] ?? false) {
                    continue;
                }
            }
            // Comments never reach the binary.
            if (!in_array(false, array_column($stack, 1), true) && !str_starts_with($directive, '//')) {
                $compiled .= $line;
            }
        }
        if ($stack !== []) {
            throw new RuntimeException(basename($file).' has an unterminated #if');
        }
    }

    return $compiled;
};
// What App Review and the IPA check (pam-native scripts/app-store-audit.py, messaging) look for.
$messaging = '/\b(import MessageUI|MessageUI|MFMessageCompose\w*|MessageComposeResult|import Messages|MSMessage\w*)\b/';
$off = $swiftFor(false);
$assert(preg_match_all($messaging, $off, $found) === 0, 'without the option no MessageUI code is compiled: '.implode(', ', array_unique($found[0])));
$assert(
    str_contains($off, 'class SmsModule') && str_contains($off, 'class ContactsModule') && str_contains($off, 'Data(Self.optionOff.utf8)'),
    'without the option the contacts module is compiled and the sms module only answers that the option is off',
);
$on = $swiftFor(true);
foreach (['import MessageUI', 'MFMessageComposeViewController()', 'MFMessageComposeViewControllerDelegate'] as $needle) {
    $assert(str_contains($on, $needle), 'with the option the composer is compiled: '.$needle);
}
$assert(!in_array('MessageUI', $descriptor['ios']['frameworks'], true), 'MessageUI is not linked into every app (the option imports it, which links it)');

// Android: the option fragment carries the smsto: query and the switch the module reads.
$assert(($descriptor['android']['manifest'] ?? null) === 'android/src/main/AndroidManifest.xml', 'the plugin manifest is the main one');
$main = new DOMDocument();
$assert($main->load($root.'/'.$descriptor['android']['manifest'], LIBXML_NONET) === true, 'the plugin manifest is XML');
$mainXpath = new DOMXPath($main);
$mainXpath->registerNamespace('a', 'http://schemas.android.com/apk/res/android');
$assert(
    $mainXpath->query('/manifest/queries/intent')->length === 1
        && $mainXpath->query('/manifest/queries/intent[action/@a:name="android.provider.action.PICK_CONTACTS"][not(data)]')->length === 1
        && $mainXpath->query('/manifest/*[not(self::queries)]')->length === 0,
    'every app gets only the system contact picker query',
);
$fragment = new DOMDocument();
$assert($fragment->load($root.'/'.$option['android']['manifest'], LIBXML_NONET) === true, 'the option manifest is XML');
$xpath = new DOMXPath($fragment);
$xpath->registerNamespace('a', 'http://schemas.android.com/apk/res/android');
$assert($xpath->query('/manifest/queries/intent[action/@a:name="android.intent.action.SENDTO"][data/@a:scheme="smsto"]')->length === 1, 'the option queries the smsto: composer');
$assert($xpath->query('/manifest/application/meta-data[@a:name="dev.pam.contacts.sms"][@a:value="true"]')->length === 1, 'the option adds the meta-data the module reads');
$assert($xpath->query('//uses-permission | //activity | //service | //receiver | //provider')->length === 0, 'the option declares no permission or component');
$kotlin = (string) file_get_contents($root.'/android/src/main/kotlin/dev/pam/contacts/SmsModule.kt');
$assert(
    str_contains($kotlin, 'const val OPTION = "dev.pam.contacts.sms"') && str_contains($kotlin, 'require(enabled()) { OPTION_OFF }') && str_contains($kotlin, 'enabled() && smsIntent('),
    'the Android module reads the option before it resolves or opens the composer',
);
foreach (new RecursiveIteratorIterator(new RecursiveDirectoryIterator($root.'/android/src/main', FilesystemIterator::SKIP_DOTS)) as $file) {
    $assert(preg_match('/smsto|SEND_SMS|READ_SMS|RECEIVE_SMS/', (string) file_get_contents($file->getPathname())) === 0 || $file->getFilename() === 'SmsModule.kt', 'no messaging declaration outside the option: '.$file->getFilename());
}

$core = $root.'/vendor/pushinbr/pam-native';
require_once $core.'/packages/native/cli/bootstrap.php';

// A scratch app with this plugin, as Composer installs it.
$app = sys_get_temp_dir().'/pam-contacts-sms-'.getmypid().'-'.hrtime(true);
mkdir($app.'/vendor/composer', 0700, true);
mkdir($app.'/vendor/plugin', 0700);
try {
    $files = new RecursiveIteratorIterator(new RecursiveCallbackFilterIterator(
        new RecursiveDirectoryIterator($root, FilesystemIterator::SKIP_DOTS),
        static fn (SplFileInfo $file): bool => !in_array($file->getFilename(), ['.git', 'vendor', 'build', '.gradle', '.pam-native'], true),
    ), RecursiveIteratorIterator::SELF_FIRST);
    foreach ($files as $file) {
        $target = $app.'/vendor/plugin/'.substr($file->getPathname(), strlen($root) + 1);
        $file->isDir() ? mkdir($target, 0700, true) : copy($file->getPathname(), $target);
    }
    $installed = json_decode((string) file_get_contents($root.'/vendor/composer/installed.json'), true, flags: JSON_THROW_ON_ERROR);
    $coreVersion = array_values(array_filter($installed['packages'], static fn (array $package): bool => $package['name'] === 'pushinbr/pam-native'))[0]['version'];
    file_put_contents($app.'/index.php', "<?php\n");
    file_put_contents($app.'/vendor/autoload.php', "<?php\n");
    file_put_contents($app.'/vendor/composer/installed.json', json_encode(['packages' => [
        ['name' => 'pushinbr/pam-native', 'version' => $coreVersion],
        ['name' => 'pushinbr/pam-native-contacts', 'version' => '0.3.0', 'install-path' => '../plugin', 'extra' => ['pam-native' => ['plugin' => 'pam-native.plugin.json']]],
    ]], JSON_UNESCAPED_SLASHES));

    $build = static function (string $plugins) use ($app, $core): array {
        file_put_contents($app.'/pam-native.json', '{"version":1,"applicationId":"app.pam.contacts","name":"Contacts","entry":"index.php","plugins":'.$plugins.'}');
        $project = Project::load($app);
        PluginPlans::writeIosPackage($project, $core);
        $plugin = array_values(array_filter($project->plugins, static fn ($plugin): bool => $plugin->package === 'pushinbr/pam-native-contacts'))[0];

        return [$plugin->enabledOptions($project->manifest), (string) file_get_contents($app.'/.pam-native/ios/PamNativePlugins/Package.swift')];
    };
    foreach (['{}', '{"contacts":{"sms":false}}'] as $plugins) {
        [$enabled, $package] = $build($plugins);
        $assert(
            $enabled === [] && !str_contains($package, 'PAM_OPTION_SMS') && !str_contains($package, 'MessageUI') && str_contains($package, '.linkedFramework("ContactsUI")'),
            'an app with plugins '.$plugins.' builds the contacts module without the composer or MessageUI',
        );
    }
    [$enabled, $package] = $build('{"contacts":{"sms":true}}');
    $assert($enabled === ['sms'] && str_contains($package, 'swiftSettings: [.define("PAM_OPTION_SMS")]'), 'sms: true compiles the plugin with PAM_OPTION_SMS');
    $rejected = null;
    try {
        $build('{"contacts":{"sms":"yes"}}');
    } catch (Throwable $error) {
        $rejected = $error->getMessage();
    }
    $assert($rejected !== null && str_contains($rejected, 'sms'), 'a value that is not true or false is an error, not a silent off');
} finally {
    $entries = new RecursiveIteratorIterator(new RecursiveDirectoryIterator($app, FilesystemIterator::SKIP_DOTS), RecursiveIteratorIterator::CHILD_FIRST);
    foreach ($entries as $entry) {
        $entry->isDir() && !$entry->isLink() ? rmdir($entry->getPathname()) : unlink($entry->getPathname());
    }
    rmdir($app);
}
