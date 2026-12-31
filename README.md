# Otterdo

An Android home-screen widget for [OpenTodo](https://github.com/OpenTodoApp/OpenTodo), the self-hosted to-do app. See your tasks, tick them off, add new ones by typing or by talking, and get your reminders, without opening the app.

<img src="docs/pictures/header.png" alt="Quick add, Yapper, and the habits and issues widgets" width="800">

## What you need

- Android 10 or later (themes need Android 12)
- An OpenTodo server reachable over `https://`
- An account that isn't end-to-end encrypted: the server can't show an encrypted account's tasks to a widget
- For Yapper only: an Anthropic or OpenAI API key

## Setup

1. Download the app from the [latest release](https://github.com/titandrive/otterdo/releases/latest) and install it, or add it to Obtainium to get updates too:

   <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/titandrive/otterdo"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="60"></a>

2. Add the **Otterdo** widget to your home screen.
3. In OpenTodo, go to **Settings → Integrations → API tokens → New token** and give it full access.
4. Tap the widget, enter your server's address and the token, and tap **Connect**.

The app lists your widgets, each with a page of its own, and what they share: the server, notifications and updates. Quick add, Yapper and the calendar are on the page of the tasks widget. Long-press a widget and choose to configure it to go straight to its page. Each habits and issues widget has a theme, font, size and opacity of its own; the main widget's are also those of the app's panes. Any of them can go without its header, to take less room.

## The task widget

<img src="docs/pictures/tasks.png" alt="Today by time of day, and Upcoming" width="800">

- **Tap the title** to choose what it shows: Today, Upcoming or the Inbox, narrowed to projects or labels, with or without habits, and Today by time of day. Tasks with a time come first each day, or those without one. Each widget keeps its own choice.
- **The Inbox** has every task without a project, also those with a date. To have it as in OpenTodo, where a task leaves once it has a date, turn off **Show tasks with a date** in the settings. The menu can narrow it to tasks without a label, without a date, or with neither.
- **Tap a circle** to complete a task. It stays crossed out for 2 seconds, so you can take it back.
- **Tap a task** to open it: edit it, reschedule it, add sub-tasks and comments, or change its priority, reminders, labels, deadline and project. Priorities go by your own names for them, if you gave them any in OpenTodo.
- **Buttons at the top:** open OpenTodo, refresh, Yapper and quick add. Refresh is hidden while live updates are on.
- **When today is finished**, an otter tells you so. Pick a brown one, one in your theme's colors or an outline in the settings, or turn it off.

<img src="docs/pictures/otters.png" alt="The empty widget with each otter: brown, in the theme's colors, and as an outline" width="800">

Without a connection the widget keeps showing the last list. What you add, change or tick is saved on the phone and sent once the server can be reached.

### Quick add

<img src="docs/pictures/panes.png" alt="Quick add, an open task, and the menu under the title" width="640">

Type a task the way you'd say it. The dates, projects and labels it recognizes are highlighted as you type.

| You type | You get |
| --- | --- |
| `Pay rent tomorrow 9am #Home @bills p1` | Pay rent, due tomorrow at 9 am, in Home, labeled bills, priority 1 |
| `Water the plants every monday` | A task that repeats every Monday |
| `Call the bank friday 2pm remind me 30 minutes before` | Due Friday at 2 pm, with a reminder at 1:30 |
| `Send the form by friday` | A deadline on Friday |

Days and times can be typed short:

| For | Type any of |
| --- | --- |
| Today | `today`, `tod`, `tdy` |
| Tomorrow | `tomorrow`, `tom`, `tmr`, `tmrw` |
| A weekday | `friday`, `fri` |
| 9 in the morning | `9am`, `9a`, `0900`, `9:00`, `at 9` |
| 9:30 in the evening | `9:30pm`, `930pm`, `930p`, `2130`, `21:30` |

So `Dentist tom 930a` is tomorrow at 9:30 am. Without `a` or `p`, a time without a colon needs all four digits: `0900`, not `900`.

It reads the line with OpenTodo's own parser, on the phone. Long-press the date button to set the date to today.

After you add a task, a card with **Undo** and **Open** shows for 2 seconds. The pin beside the task name sets whether quick add stays open for the next task or closes.

### Yapper

Tap the microphone and talk. Tasks appear while you're still speaking, with their dates, sub-tasks and projects, and nothing is added until you tap **Add**.

<img src="docs/pictures/yapper.png" alt="Several tasks from one sentence, eggs added to tomorrow's grocery list, and a choice between two packing lists" width="640">

- **Change the list by voice:** "make that Friday", "add eggs to the store one", "never mind the dentist".
- **Or by hand:** tap a task to edit it.
- **Tap the microphone** to pause and go on. The arrow clears the list and starts over, with 5 seconds to undo.

You can also add to a task you already have: "add eggs to tomorrow's grocery list". The task is shown before anything is added, and if several could be meant, they are numbered: tap one or say "number two". If there is none, a new list is made.

It uses Claude (Haiku 5.5) or ChatGPT (GPT-6 Luna), whichever you choose in the widget's settings, with your own API key from [Anthropic](https://platform.claude.com) or [OpenAI](https://platform.openai.com). Both are paid per use; a Claude or ChatGPT subscription is something else.

#### Which project a task goes to

A project you name out loud always wins. Otherwise it depends on **Default location** in the settings: the Inbox, the last one used, a project you pick, or **Smart selection**.

Smart selection goes by the notes on your projects in OpenTodo. Write what belongs in a project after `Otterdo:`, at the start of a line:

```
Otterdo: Anything about the house, repairs and the garden.
```

Only that paragraph is read. The rest of the note, and any note without `Otterdo:`, is ignored. When no project clearly fits, Yapper picks the closest one. Turn off **Always pick a project** to have those tasks go to the Inbox instead.

A project without an `Otterdo:` note only gets the tasks you name it for. If no project has one, everything else goes to the Inbox.

### Reminders

The widget can show your OpenTodo reminders as notifications, with up to three buttons that you choose and order in the settings: **Complete**, **Schedule**, **Snooze**, **Tomorrow**, **This weekend** and **Snooze for…**. The phone sets the alarms itself, so there is no push service involved. If the OpenTodo app also sends you notifications, turn those off so each reminder shows once.

## The habits widget

<img src="docs/pictures/habits.png" alt="The habits widget as a week of dots, as large rings, and at three small sizes" width="800">

**Otterdo habits** is a widget of its own for the habits you track in OpenTodo.

- **Tap the title** to choose the layout: 7 days with a dot for each, or a large ring for each habit with just today. In its settings the 7 days are the last ones or this week, from the day you pick. They can stand under the time of day they are for. Pick which habits it shows there too; each widget keeps its own choice.
- **Make it smaller** and it adapts: a line for each habit when narrow, a row of rings when low, and at the size of an icon the next habit to do, checked with a tap. The name then opens the last days.
- **Tap a ring** to log today, and again to take it back. A habit with an amount, like 8 glasses, goes up a step per tap, past its goal too. With *Tap past the goal to clear* in the widget's settings, the tap after the goal clears the day instead.
- **Tap the dots** to change a day that has passed: tap the day to pick it, then set it below as done or not, kept or slipped, or change its amount. A red cross is a day you slipped on a habit to avoid.
- **Tap a name** to open the habit in OpenTodo. With the large rings it opens the last days, as there are no dots.

## The issues widget

<img src="docs/pictures/issues.png" alt="Open issues under their repositories" width="420">

**Otterdo issues** lists the open issues OpenTodo brings in from GitHub and other trackers (in OpenTodo, **Settings → Integrations**), under their repositories.

- **Tap an issue** to open it where it is tracked.
- **Tap a circle** to check it off in OpenTodo. The issue itself stays open.
- **Tap refresh** to have OpenTodo look for new issues now. It allows 12 checks an hour.
- **Tap the title** to pick which repositories it shows, and to filter and sort the issues.
- **Tap a repository** to fold it to its name and the number of its issues, and again to open it.
- **With many issues,** the same menu can show only some labels or hide some, only those added in the last 7 or 30 days, the first few of each repository, and sort them by age or priority. Labels are there once **Use issue labels as labels** is on for the connection in OpenTodo.

New issues also come as notifications, with or without the widget; a switch in the settings turns them off. They are as quick as OpenTodo's own checks, every 15 minutes at best.

OpenTodo imports only issues assigned to you unless you tell it otherwise. For every new issue in a repository, edit the connection there and choose **all issues in these repositories**.

## Settings

<img src="docs/pictures/settings.png" alt="The app and the page of the tasks widget, dark and light" width="800">

- **Updates:** check every 15, 30 or 60 minutes, or **Live**, which refreshes the moment a task changes. Live keeps a connection open and shows a silent notification.
- **Theme:** all the same themes as OpenTodo: the built-in ones, those added to your server, and custom themes you made yourself. It follows the theme you use in OpenTodo, light and dark, or you can pick another one.
- **Font:** Inter like OpenTodo, the system font, or a TTF or OTF file of your own, and its size.
- **Background opacity**, haptics, how many days Upcoming shows, snooze length, week start and weekend, the default location for new tasks, the otter, and what a tap on the empty widget opens.

## Privacy

- The OpenTodo token is encrypted on the phone and sent only to your server.
- The Anthropic and OpenAI keys are encrypted the same way, and each is sent only to its own company.
- Nothing goes to Anthropic or OpenAI unless you use Yapper, and then only to the one you chose, apart from checking the key when you save it. Opening it sends your project and label names, and with Smart selection the part of your project notes described above, up to 2,000 characters each. As you talk, it also sends your words and the list so far. Your existing tasks are never sent: the one you want to add to is found on the phone.
- **Keep a log** under Yapper is off unless you turn it on. It saves what you said, the answers and your corrections in a file on the phone, for finding out why something went wrong. The file is never sent anywhere, and lines older than 14 days go the next time you use Yapper.
- Speech is turned into text by Android. It happens on the phone when your language is available there, and otherwise through the phone's usual speech service.
- There are no analytics and no servers of its own.

## Building

You need JDK 17 or later and the Android SDK (platform 37).

```bash
./gradlew testDebugUnitTest assembleRelease
```

The APK ends up in `app/build/outputs/apk/release/`. It is signed with your debug key, so it is for installing yourself. To sign with a key of your own, add `-PreleaseKey=<folder>`: the folder holds the key as `release.p12`, with the alias `otterdo`, and its password in a file named `password`.

The app includes scripts built from OpenTodo's parser and themes. They're already in the repo. To update them from a newer OpenTodo, with Node installed:

```bash
cd parser
npm install
node build.mjs /path/to/OpenTodo
node themes.mjs /path/to/OpenTodo
```

## Credits

- [OpenTodo](https://github.com/OpenTodoApp/OpenTodo): the quick add parser and theme code, AGPL-3.0-only ([license](app/OpenTodo-LICENSE.txt), [notice](app/OpenTodo-NOTICE.txt))
- The built-in theme palettes: [their authors and licenses](app/OpenTodo-Themes-CREDITS.md)
- [Lucide](https://lucide.dev): the icons ([license](app/Lucide-LICENSE.txt))
- [Fluent Emoji](https://github.com/microsoft/fluentui-emoji): the otter, MIT ([license](app/Fluent-Emoji-LICENSE.txt))
- [Inter](https://rsms.me/inter/): the default font, SIL Open Font License ([license](app/Inter-OFL.txt))

## License

[AGPL-3.0](LICENSE), as it includes code from OpenTodo.

---

Created with [Claude](https://claude.com/claude-code).
