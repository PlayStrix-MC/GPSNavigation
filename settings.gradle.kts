rootProject.name = "GPSNavigation"

// Заглушка API DisplayLib только для компиляции: настоящий DisplayLib не публикуется в Maven,
// а без него из чистого клона проект не собирался. В итоговый jar заглушка не попадает.
include("displaylib-api-stub")
